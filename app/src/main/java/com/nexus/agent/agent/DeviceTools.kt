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
import android.app.KeyguardManager
import android.os.PowerManager
import kotlinx.coroutines.delay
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
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 앱 실행, 일정, 알람, 파일 같은 직접 실행 도구 */
object DeviceTools {

    private fun norm(s: String) = AppMatcher.norm(s)

    private var appsCache: List<AppInfo> = emptyList()
    private var appsCacheAt = 0L

    fun launchableApps(ctx: Context): List<AppInfo> {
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
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label }
        appsCache = list; appsCacheAt = now
        return list
    }

    /** 빠른 처리용: 이름이 앱과 확실히 맞을 때만 돌려준다 (애매하면 null → AI 에게 맡김). */
    fun findAppStrict(ctx: Context, name: String): AppInfo? =
        AppMatcher.findStrict(name, launchableApps(ctx))

    /** 매칭된 앱을 실제로 실행한다. */
    fun launchApp(ctx: Context, app: AppInfo): Pair<Boolean, String> {
        val launch = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
            ?: return false to "${app.label} 앱을 실행할 수 없습니다."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            ctx.startActivity(launch)
            true to "${app.label}(${app.pkg}) 실행"
        } catch (e: Exception) {
            false to "${app.label} 실행 실패: ${e.message}"
        }
    }

    /** 1.0.118 — 지금 실행 중인 앱 자신의 패키지명 (커스텀 패키지여도 자기 자신을 알아본다) */
    private fun selfPackage(ctx: Context): String =
        runCatching { ctx.packageName }.getOrNull().orEmpty().ifBlank { AppMatcher.SELF_PACKAGE }

    /**
     * 1.0.120 — open_app 재호출이 현재 화면에 이미 열려 있는 앱을 다시 열려 할 때 돌려주는 명확한 안내 문구 (순수 로직 · 단위 테스트 대상).
     *  사용자 제보: "녹스 쓰고 피클 보고" 처럼 앱을 오가며 반복하는 작업에서 open_app 재호출이 조용히 성공 처리돼
     *  모델이 같은 앱을 계속 다시 열려 하던 문제.
     */
    fun alreadyOpenMessage(label: String, pkg: String): String =
        "이미 '${label.trim().ifBlank { pkg }}'($pkg) 앱이 현재 화면에 열려 있습니다. 다시 열 필요 없이 바로 이 화면에서 조작하세요."

    /** 1.0.120 — open_app 관찰 결과가 '이미 현재 화면에 열려 있음' 안내인지 (AgentEngine 이 무진행으로 세지 않게 판별) */
    fun isAlreadyOpenObservation(observation: String): Boolean =
        observation.contains("앱이 현재 화면에 열려 있습니다")

    /** 1.0.120 — 지금 화면의 포그라운드 패키지 (접근성 서비스 우선 · 앱 UI 포그라운드면 자기 패키지) */
    private fun foregroundPackage(ctx: Context): String {
        val fromSvc = runCatching { NexusAccessibilityService.instance?.currentForegroundPackage().orEmpty() }.getOrDefault("")
        if (fromSvc.isNotBlank()) return fromSvc
        return if (NexusApp.isAppInForeground) selfPackage(ctx) else ""
    }

    /** 점수 기반으로 가장 잘 맞는 앱을 찾아 실행한다. 비슷한 앱을 잘못 여는 문제를 막는다. */
    fun openApp(ctx: Context, name: String): Pair<Boolean, String> {
        val apps = launchableApps(ctx)
        if (name.isBlank()) return false to "앱 이름이 비어 있습니다."
        // 1.0.118 — 자기 자신(NOX)을 부를 때는 설치 목록을 뒤지거나 플레이스토어로 헤매지 않는다
        val selfPkg = selfPackage(ctx)
        val frontPkg = foregroundPackage(ctx)
        if (AppMatcher.isSelfAppName(name) || name.trim().equals(selfPkg, ignoreCase = true)) {
            // 1.0.120 — 이미 NOX 화면이 열려 있으면 다시 띄우지 않고 명확한 '이미 열려 있음' 안내를 돌려준다
            if (NexusApp.isAppInForeground || frontPkg == selfPkg) {
                val selfLabel = apps.firstOrNull { it.pkg == selfPkg }?.label ?: "NOX"
                return true to alreadyOpenMessage(selfLabel, selfPkg)
            }
            val selfApp = apps.firstOrNull { it.pkg == selfPkg } ?: AppInfo("NOX", selfPkg)
            val brought = launchApp(ctx, selfApp)
            if (brought.first) return true to "이미 실행 중인 NOX 앱 화면을 앞으로 가져왔습니다."
            return true to "이미 NOX 앱 화면에 있습니다."
        }
        val best = AppMatcher.find(name, apps)
            ?: return false to openAppNotFoundMessage(name, apps)
        // 1.0.120 — 요청한 앱이 이미 현재 화면(포그라운드)에 열려 있으면 다시 실행하지 않고 명확한 피드백을 돌려준다
        if (frontPkg.isNotBlank() && frontPkg == best.app.pkg) {
            return true to alreadyOpenMessage(best.app.label, best.app.pkg)
        }
        return launchApp(ctx, best.app)
    }

    /** 1.0.118 — open_app 실패 안내: 후보 + 전체 목록(list_apps) + 홈/앱 서랍 → 플레이스토어 우선순위 (순수 로직 · 단위 테스트 대상) */
    fun openAppNotFoundMessage(name: String, apps: List<AppInfo>): String {
        val similar = AppMatcher.suggestions(name, apps).joinToString(", ").ifBlank { "없음" }
        val listPart = if (apps.isNotEmpty() && apps.size <= 25) {
            "\n설치된 앱 전체 목록 (${apps.size}개):\n" + AppMatcher.formatInstalledApps(apps)
        } else {
            "\n지금 설치된 앱 전체 목록은 list_apps (검색은 list_apps{query=\"이름\"}) 로 1스텝에 바로 확인할 수 있다."
        }
        return "'${name.trim()}' 앱을 찾지 못했습니다. 비슷한 앱: $similar. " +
            "다음 순서로 찾아라: ① 먼저 list_apps 로 설치된 실제 앱 이름/패키지를 확인해 그 이름·패키지로 open_app 을 다시 부른다. " +
            "② 그래도 없으면 플레이스토어부터 가지 말고 home 후 홈 화면·앱 서랍(앱스 탭)에서 직접 눈으로 찾는다. " +
            "③ 플레이스토어는 기기에 정말 설치되지 않았을 때만 마지막 수단으로 쓴다. 참고: 녹스=NOX(com.nexus.agent), 피클=Pickle." +
            listPart
    }

    /**
     * 1.0.118 — 기기에 설치된 실행 가능한 앱 전체(또는 query 로 걸러낸) 목록을 `앱이름 (패키지명)` 형식으로 돌려준다.
     * open_app 이 앱을 못 찾았을 때 모델이 1스텝 만에 정확한 이름·패키지를 알 수 있게 한다.
     */
    fun listApps(ctx: Context, query: String = ""): Pair<Boolean, String> {
        val apps = launchableApps(ctx)
        return true to AppMatcher.formatInstalledApps(apps, query)
    }

    // ─────────── 화면 깨우기 · 잠금 대응 ───────────

    /**
     * 화면이 꺼져 있으면 켠다. WAKE_LOCK 권한이 있을 때만 동작하며,
     * 구형 상수(ACQUIRE_CAUSES_WAKEUP)는 일부 기기 호환을 위해 그대로 쓴다.
     */
    @Suppress("DEPRECATION")
    fun wakeScreen(ctx: Context): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.WAKE_LOCK) != PackageManager.PERMISSION_GRANTED) return false
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
        if (pm.isInteractive) return true
        return try {
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "nexus:screen-wake",
            )
            lock.setReferenceCounted(false)
            lock.acquire(3000L)
            true
        } catch (e: Exception) {
            try {
                val lock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "nexus:screen-wake-dim",
                )
                lock.setReferenceCounted(false)
                lock.acquire(3000L)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun isLocked(ctx: Context): Boolean {
        val km = ctx.getSystemService(KeyguardManager::class.java) ?: return false
        return km.isKeyguardLocked
    }

    /**
     * 화면을 깨우고, 잠금 화면이면 아래→위 스와이프를 한 번 시도한다.
     * 1.0.78 — 스와이프 뒤에도 잠금이 남아 있고 저장된 [unlockPin] 이 있으면 잠금화면 PIN/비밀번호 입력까지 자동으로 해제한다.
     * 사용자에게 "핸드폰 열어 달라 / 잠금을 풀어 달라 / 깨워 달라"고 묻지 않는다.
     */
    suspend fun prepareScreen(ctx: Context, svc: NexusAccessibilityService?, swipe: Boolean = true, unlockPin: String? = null) {
        wakeScreen(ctx)
        if (!isLocked(ctx)) return
        if (swipe && svc != null) {
            runCatching { svc.unlockSwipeOnce() }
            delay(350)
        }
        // 화면이 켜지고 잠금 화면이 올라올 시간을 아주 짧게 준다
        delay(150)
        // 1.0.78 — 스와이프만으로는 풀리지 않는 PIN/비밀번호 잠금: 저장된 PIN 이 있으면 자동으로 입력해 해제한다
        if (svc != null && isLocked(ctx) && !unlockPin.isNullOrBlank()) {
            val entered = runCatching { svc.enterPinOrPassword(unlockPin) }.getOrDefault(false)
            if (entered) delay(450)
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
            return false to "캘린더 읽기 권한이 없습니다. NOX 설정 → 화면 제어 권한에서 캘린더 권한을 켜야 합니다. (대신 캘린더 앱을 열어 화면으로 확인할 수 있음)"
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

    /**
     * 1.0.99 — 한 번에 스캔 + 페이지네이션(기본 60 · 최대 100) + 총 개수/현재 범위/다음 offset 힌트/하위 폴더 목록.
     * 이전에는 `.take(25)` 하드캡뿐이라 파일이 25개를 넘으면 모델이 같은 폴더를 끝없이 다시 스캔했다.
     */
    fun listFiles(
        folder: String,
        ext: String?,
        offset: Int = 0,
        limit: Int = FileLister.DEFAULT_LIMIT,
    ): Pair<Boolean, String> {
        if (!hasAllFilesAccess()) {
            return false to "'모든 파일 접근' 권한이 없어 파일 목록을 볼 수 없습니다. 사용자가 NOX 설정 → 화면 제어 권한에서 권한을 켜야 합니다. (대신 내 파일 앱을 열어 화면으로 볼 수 있음)"
        }
        val dir = resolveFolder(folder)
        if (!dir.isDirectory) return false to "폴더가 없습니다: ${dir.absolutePath}"
        val all = FileLister.collect(dir, ext)
        return true to FileLister.render(dir, folder.ifBlank { "Download" }, all, offset, limit)
    }

    // ─────────── 1.0.98 — 파일 정리 도구 (mkdir · move_file · rename_file) ───────────

    /** 1.0.98 — 파일 정리 도구가 다루는 허용 저장소 루트 (외부 저장소 전체: Download·Documents·Pictures 등 포함) */
    @Suppress("DEPRECATION")
    fun fileOrgRoot(): File = Environment.getExternalStorageDirectory()

    private fun fileOrgGuard(): String? =
        if (!hasAllFilesAccess()) "'모든 파일 접근' 권한이 없어 파일을 정리할 수 없습니다. 사용자가 NOX 설정 → 화면 제어 권한에서 권한을 켜야 합니다." else null

    /** 1.0.98 — 폴더 생성 (상위 폴더 자동 생성 · 허용 저장소 밖·보호 경로 차단) */
    fun mkdir(path: String): Pair<Boolean, String> {
        fileOrgGuard()?.let { return false to it }
        val r = FileOrganizer.mkdir(fileOrgRoot(), path)
        return r.ok to r.message
    }

    /** 1.0.98 — 파일 이동 (대상 폴더 자동 생성 · 덮어쓰기 금지 · 허용 저장소 밖·보호 경로 차단) */
    fun moveFile(from: String, to: String): Pair<Boolean, String> {
        fileOrgGuard()?.let { return false to it }
        val r = FileOrganizer.moveFile(fileOrgRoot(), from, to)
        return r.ok to r.message
    }

    /** 1.0.98 — 파일 이름 변경 (확장자 누락 시 기존 확장자 유지 · 덮어쓰기 금지 · 경로 이탈 차단) */
    fun renameFile(path: String, newName: String): Pair<Boolean, String> {
        fileOrgGuard()?.let { return false to it }
        val r = FileOrganizer.renameFile(fileOrgRoot(), path, newName)
        return r.ok to r.message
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

    // ─────────── 1.0.25 생성 파일 아웃박스 + 다운로드 카드 ───────────

    data class OutboxResult(val ok: Boolean, val message: String, val attachment: GeneratedFileAttachment? = null)

    /**
     * 채팅·탭에서 만든 결과물을 잠깐 두는 앱 내부 폴더(filesDir/nexus_outbox).
     * 1.0.25 부터는 만들자마자 보관함 탭이나 Download 에 자동 저장하지 않고,
     * 이 파일을 가리키는 채팅 다운로드 카드([다운로드]·[열기]·[보관함에 저장])를 먼저 띄운다.
     */
    fun outboxDir(ctx: Context): File = File(ctx.filesDir, "nexus_outbox").apply { runCatching { mkdirs() } }

    private fun uniqueOutboxFile(ctx: Context, rawName: String, fallbackExt: String): File {
        val dir = outboxDir(ctx)
        val safe = com.nexus.agent.data.LibraryCodec.safeName(rawName.ifBlank { "nexus_${System.currentTimeMillis()}.$fallbackExt" }, "nexus.$fallbackExt")
        val withExt = if (safe.contains('.')) safe else "$safe.$fallbackExt"
        val existing = dir.listFiles()?.map { it.name }?.toSet().orEmpty()
        return File(dir, com.nexus.agent.data.LibraryCodec.uniqueName(existing, withExt))
    }

    /** 바이트를 아웃박스에 저장하고 다운로드 카드 메타데이터를 돌려준다 (보관함·다운로드에 자동 저장하지 않음). */
    fun saveBytesToOutbox(ctx: Context, displayName: String, bytes: ByteArray, mime: String = ""): OutboxResult = try {
        val extGuess = when {
            mime.contains("png") -> "png"; mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            mime.contains("webp") -> "webp"; mime.contains("mp4") -> "mp4"; mime.contains("pdf") -> "pdf"
            mime.contains("wordprocessingml") -> "docx"; mime.startsWith("text/") -> "txt"
            else -> displayName.substringAfterLast('.', "bin").lowercase()
        }
        val f = uniqueOutboxFile(ctx, displayName, extGuess)
        f.writeBytes(bytes)
        val m = mime.ifBlank { mimeOf(f.extension.lowercase()) }
        OutboxResult(true, "준비 완료: ${f.name}", GeneratedFileAttachment.create(f.name, m, f.length(), f.absolutePath))
    } catch (e: Exception) {
        OutboxResult(false, "파일을 만들지 못했어요: ${e.message}")
    }

    /**
     * 1.0.81 — 파일을 만들자마자 Download/NOX/ 공용 다운로드 폴더에도 바로 저장한다 ("파일 생성하고 바로 다운로드").
     * 성공하면 attachment.savedToDownloads = true 로 표시해 채팅 카드에 "저장됨 · Download/NOX/파일명" 을 보여 준다.
     */
    private fun autoDownloadToPublic(ctx: Context, att: GeneratedFileAttachment): GeneratedFileAttachment {
        val msg = runCatching { downloadOutbox(ctx, att) }.getOrDefault("")
        return if (msg.startsWith("다운로드")) att.copy(savedToDownloads = true) else att
    }

    /** 텍스트 문서를 아웃박스 + Download/NOX 에 만들고 채팅 다운로드 카드로 전달할 결과를 돌려준다. */
    fun saveTextToOutbox(ctx: Context, name: String, content: String): OutboxResult {
        val safe = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "nexus_${System.currentTimeMillis()}.txt" }
            .let { if (it.contains('.')) it else "$it.txt" }
        val r = saveBytesToOutbox(ctx, safe, content.toByteArray(Charsets.UTF_8), mimeOf(safe.substringAfterLast('.', "txt").lowercase()))
        val savedRaw = r.attachment ?: return r
        // 1.0.81 — 만들자마자 Download/NOX 에도 저장
        val a = autoDownloadToPublic(ctx, savedRaw)
        val where = if (a.savedToDownloads) " · Download/NOX 에 바로 저장됨" else ""
        return r.copy(attachment = a, message = "파일을 만들었어요: ${a.name} (${a.sizeLabel()}). 채팅 다운로드 카드로 전달했다 — 사용자는 [열기]로 바로 보거나 [다운로드]로 다시 저장할 수 있다.$where")
    }

    /**
     * 표준 OOXML(.docx) 문서를 만들어 아웃박스에 둔다.
     * 외부 라이브러리 없이 [DocxBuilder] 가 만든 바이트를 그대로 쓴다.
     * 1.0.25 — 보관함 탭에 자동 저장하지 않는다(사용자가 카드에서 [보관함에 저장]을 누를 때만).
     * 1.0.81 — 만들자마자 Download/NOX/ 공용 다운로드 폴더에도 바로 저장한다.
     */
    fun saveDocxToOutbox(ctx: Context, name: String, title: String, content: String, open: Boolean = false): OutboxResult {
        val base = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "nexus_${System.currentTimeMillis()}" }
        val stem = base.substringBeforeLast('.', base).ifBlank { "nexus" }
        val docTitle = title.trim().ifBlank { stem }
        val bytes = try {
            DocxBuilder.build(docTitle, content)
        } catch (e: Exception) {
            return OutboxResult(false, "DOCX 생성 실패: ${e.message}")
        }
        val r = saveBytesToOutbox(ctx, "$stem.docx", bytes, DocxBuilder.MIME)
        val savedRaw = r.attachment ?: return r
        val a = autoDownloadToPublic(ctx, savedRaw)
        var msg = "문서를 만들었어요: ${a.name} (${a.sizeLabel()}). 채팅 다운로드 카드로 전달했다 — 사용자는 [열기]로 바로 보거나 [다운로드]로 다시 저장할 수 있다." +
            (if (a.savedToDownloads) " · Download/NOX 에 바로 저장됨" else "")
        if (open) {
            val (ok, om) = openOutbox(ctx, a)
            msg += " · " + om + (if (ok) "" else " (파일 경로: ${a.path})")
        }
        return r.copy(attachment = a, message = msg)
    }

    /**
     * 1.0.81 — 안드로이드 기본 [PdfBuilder] 로 실제 A4 .pdf 파일을 만들어 아웃박스에 두고,
     * 만들자마자 Download/NOX/ 공용 다운로드 폴더에도 저장한다.
     * 결과는 [GeneratedFileAttachment] (kind=document, mime=application/pdf) 로 채팅 다운로드 카드에 붙는다.
     */
    fun savePdfToOutbox(ctx: Context, name: String, title: String, content: String, open: Boolean = false): OutboxResult {
        val base = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "nexus_${System.currentTimeMillis()}" }
        val stem = base.substringBeforeLast('.', base).ifBlank { "nexus" }
        val docTitle = title.trim().ifBlank { stem }
        val bytes = try {
            PdfBuilder.build(docTitle, content)
        } catch (e: Exception) {
            return OutboxResult(false, "PDF 생성 실패: ${e.message}")
        }
        val pages = runCatching { PdfBuilder.pageCount(docTitle, content) }.getOrDefault(0)
        val r = saveBytesToOutbox(ctx, "$stem.pdf", bytes, PdfBuilder.MIME)
        val savedRaw = r.attachment ?: return r
        val a = autoDownloadToPublic(ctx, savedRaw)
        var msg = "PDF를 만들었어요: ${a.name} (${pages}장, ${a.sizeLabel()}). 채팅 다운로드 카드로 전달했다 — [열기]로 바로 보거나 [다운로드]로 다시 저장할 수 있다." +
            (if (a.savedToDownloads) " · Download/NOX 에 바로 저장됨" else "")
        if (open) {
            val (ok, om) = openOutbox(ctx, a)
            msg += " · " + om + (if (ok) "" else " (파일 경로: ${a.path})")
        }
        return r.copy(attachment = a, message = msg)
    }

    /** 다운로드 버튼: Android MediaStore.Downloads 의 Download/NOX/ 에 실제로 저장한다. */
    fun downloadOutbox(ctx: Context, att: GeneratedFileAttachment): String {
        val f = File(att.path)
        if (!f.isFile) return "파일을 찾지 못했어요: ${att.name}"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, att.name)
            put(MediaStore.Downloads.MIME_TYPE, att.mime.ifBlank { mimeOf(att.ext) })
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NOX")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return try {
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return "다운로드 저장 실패"
            resolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: return "다운로드 저장 실패"
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            runCatching { resolver.update(uri, done, null, null) }
            "다운로드 폴더에 저장됨 (${att.name})"
        } catch (e: Exception) {
            "다운로드 저장 실패: ${e.message}"
        }
    }

    /** 열기 버튼: FileProvider URI 로 기본 뷰어 앱에서 바로 연다. */
    fun openOutbox(ctx: Context, att: GeneratedFileAttachment): Pair<Boolean, String> = openFile(ctx, att.path)

    /** 1.0.96 — GitHub 도메인에만 토큰을 보낸다 (다른 사이트로 토큰 유출 금지) */
    private fun isGitHubHost(url: String): Boolean = runCatching {
        val host = URL(url).host.lowercase()
        host == "github.com" || host.endsWith(".github.com") || host == "githubusercontent.com" || host.endsWith(".githubusercontent.com")
    }.getOrDefault(false)

    /**
     * 1.0.96 — 외부 URL(http/https · GitHub 릴리스 APK·에셋·일반 파일 링크)을 내려받아 아웃박스 + Download/NOX 에 저장하고
     * 채팅 다운로드·공유 카드([다운로드]·[열기]·[공유]·[보관함에 저장])로 전달한다.
     * [token] 은 GitHub 도메인에만 Authorization: Bearer 로 붙여 비공개 릴리스 에셋도 받는다.
     */
    fun downloadUrlToOutbox(ctx: Context, url: String, name: String = "", token: String = ""): OutboxResult {
        val start = url.trim()
        if (!start.startsWith("http://") && !start.startsWith("https://")) {
            return OutboxResult(false, "download_file 에는 http(s) URL 이 필요해요: $start")
        }
        return try {
            var current = start
            var hops = 0
            while (true) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "NOX-Android/1.0.96")
                    setRequestProperty("Accept", "*/*")
                    if (token.isNotBlank() && isGitHubHost(current)) setRequestProperty("Authorization", "Bearer $token")
                }
                val code = try { conn.responseCode } catch (e: Exception) {
                    conn.disconnect()
                    return OutboxResult(false, "다운로드 실패: ${e.message?.take(160)}")
                }
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank()) return OutboxResult(false, "다운로드 실패: 리다이렉트 위치 없음 (HTTP $code)")
                    current = URL(URL(current), loc).toString()
                    if (++hops > 6) return OutboxResult(false, "다운로드 실패: 리다이렉트가 너무 많아요")
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    return OutboxResult(false, "다운로드 실패: HTTP $code ($current)")
                }
                val contentType = conn.contentType.orEmpty().substringBefore(';').trim()
                var fileName = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (fileName.isBlank()) {
                    val cd = conn.getHeaderField("Content-Disposition").orEmpty()
                    val m = Regex("filename\\*?=(?:UTF-8''|\\\")?([^\\\";]+)", RegexOption.IGNORE_CASE).find(cd)
                    fileName = m?.groupValues?.getOrNull(1)?.let { runCatching { URLDecoder.decode(it.trim(), "UTF-8") }.getOrDefault(it) }.orEmpty()
                }
                if (fileName.isBlank()) fileName = URL(current).path.substringAfterLast('/').ifBlank { "download_${System.currentTimeMillis()}.bin" }
                val fallbackExt = when {
                    contentType.contains("zip", true) -> "zip"
                    contentType.contains("apk", true) || contentType.contains("android.package", true) -> "apk"
                    contentType.contains("pdf", true) -> "pdf"
                    contentType.contains("json", true) -> "json"
                    else -> "bin"
                }
                if (!fileName.contains('.')) fileName = "$fileName.$fallbackExt"
                val dir = outboxDir(ctx)
                val safe = com.nexus.agent.data.LibraryCodec.safeName(fileName, "download.$fallbackExt")
                val f = File(dir, com.nexus.agent.data.LibraryCodec.uniqueName(dir.listFiles()?.map { it.name }?.toSet().orEmpty(), safe))
                conn.inputStream.use { input -> f.outputStream().use { out -> input.copyTo(out) } }
                conn.disconnect()
                if (!f.isFile || f.length() <= 0L) {
                    runCatching { f.delete() }
                    return OutboxResult(false, "다운로드 실패: 내려받은 파일이 비어 있어요")
                }
                val mime = contentType.ifBlank { mimeOf(f.extension.lowercase()) }
                val att = autoDownloadToPublic(ctx, GeneratedFileAttachment.create(f.name, mime, f.length(), f.absolutePath))
                return OutboxResult(
                    true,
                    "파일을 내려받았어요: ${att.name} (${att.sizeLabel()}). 채팅 다운로드·공유 카드로 전달했다 — [열기]·[공유]·[다운로드]로 바로 쓰거나 카톡·메일로 보낼 수 있다." +
                        (if (att.savedToDownloads) " · Download/NOX 에 저장됨" else ""),
                    att,
                )
            }
            OutboxResult(false, "다운로드 실패")
        } catch (e: Exception) {
            OutboxResult(false, "다운로드 실패: ${e.message?.take(160)}")
        }
    }

    /** 1.0.96 — 기기 안의 기존 파일을 아웃박스로 복사해 채팅 다운로드·공유 카드로 띄운다 ([열기]·[공유]·[다운로드]). */
    fun attachFileToOutbox(ctx: Context, pathIn: String): OutboxResult {
        val f = resolveFile(ctx, pathIn) ?: return OutboxResult(false, "파일을 찾지 못했어요: $pathIn")
        if (!f.isFile) return OutboxResult(false, "파일이 아니에요: ${f.name}")
        return try {
            val dir = outboxDir(ctx)
            val existing = dir.listFiles()?.map { it.name }?.toSet().orEmpty()
            val target = File(dir, com.nexus.agent.data.LibraryCodec.uniqueName(existing, com.nexus.agent.data.LibraryCodec.safeName(f.name, "file.bin")))
            if (f.canonicalPath != target.canonicalPath) f.copyTo(target, overwrite = false)
            val mime = mimeOf(target.extension.lowercase())
            val att = autoDownloadToPublic(ctx, GeneratedFileAttachment.create(target.name, mime, target.length(), target.absolutePath))
            OutboxResult(
                true,
                "파일을 채팅 다운로드·공유 카드로 가져왔어요: ${att.name} (${att.sizeLabel()})" + (if (att.savedToDownloads) " · Download/NOX 에 저장됨" else ""),
                att,
            )
        } catch (e: Exception) {
            OutboxResult(false, "파일을 가져오지 못했어요: ${e.message?.take(160)}")
        }
    }

    /** 파일 이름에 맞는 MIME 을 돌려준다 (docx 등 MimeTypeMap 이 모르는 형식 포함). */
    private fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "docx" -> DocxBuilder.MIME
        "txt", "md", "log", "csv" -> "text/plain"
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "*/*"
    }

    /** "저장 완료: /경로/파일.docx" 나 "Download/NEXUS/파일.docx", 아웃박스 경로 같은 것을 실제 파일로 찾는다. */
    @Suppress("DEPRECATION")
    private fun resolveFile(ctx: Context, pathIn: String): File? {
        val p = pathIn.trim().removePrefix("저장 완료:").trim()
        if (p.isEmpty()) return null
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val base = p.substringAfterLast('/')
        val candidates = listOfNotNull(
            File(p),
            File(dl, p),
            File(File(dl, "NEXUS"), p),
            File(File(dl, "NEXUS"), base),
            File(dl, base),
            File(outboxDir(ctx), base),
        )
        return candidates.firstOrNull { it.isFile }
    }

    /** 저장된 파일을 다른 앱(문서 뷰어 등)으로 연다. FileProvider URI + ACTION_VIEW. */
    fun openFile(ctx: Context, pathIn: String): Pair<Boolean, String> {
        val f = resolveFile(ctx, pathIn) ?: return false to "파일을 찾지 못했습니다: $pathIn"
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
