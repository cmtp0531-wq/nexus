package com.nexus.agent

import android.app.ApplicationExitInfo
import com.nexus.agent.agent.WorkStopPolicy
import com.nexus.agent.data.CrashLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.50 —
 * ① AgentWorkService OS 강제 종료 원천 차단: 외부 stopService 제거 · onStartCommand 에서 startForeground 우선 ·
 *    requestStopIfIdle 자기 종료(메인 스레드) · stop() 은 카운트만 감소 · WorkStopPolicy 순수 정책
 * ② NexusApp.isAppInForeground (ActivityLifecycleCallbacks startedActivityCount) — 앱이 실제 포그라운드일 때만 startForegroundService
 * ③ ONNX 오프라인 신경망 TTS 워밍업 4초 지연 + runCatching
 * ④ CacheJanitor: cacheDir 의 12시간 지난 TTS·동영상·카메라 임시 파일 자동 삭제 (순수 판별 + 실제 파일 삭제)
 * ⑤ Speaker: 재생이 끝난 임시 오디오 파일 즉시 delete() (오프라인 · 클라우드 · 스트리밍 try/finally)
 * ⑥ CrashLog: Android 11+ ApplicationExitInfo(최근 5건) OS 강제 종료 사유·description + 설정 크래시 로그 뷰어 표시
 * ⑦ 버전 50
 */
class Version150Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun serviceSrc() = src("src/main/java/com/nexus/agent/agent/AgentWorkService.kt")
    private fun appSrc() = src("src/main/java/com/nexus/agent/NexusApp.kt")
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun crashSrc() = src("src/main/java/com/nexus/agent/data/CrashLog.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")

    // ─────────── 1. AgentWorkService OS 강제 종료 원천 차단 ───────────

    @Test fun agentWorkServiceStartsForegroundFirstAndNeverStopsExternally() {
        val s = serviceSrc()
        // 1.0.50 — 외부에서 서비스를 직접 내리던 호출 완전 제거 (startForeground 전에 내려가면 OS 가 프로세스를 즉사시킴)
        assertFalse("외부 서비스 종료 호출이 남아 있으면 startForeground 전 종료로 즉사할 수 있다", s.contains("stopService("))
        assertFalse(s.contains("context.stopService"))

        // onStartCommand 진입 즉시 startForeground 먼저 → 그 다음에야 activeCount <= 0 판단
        val cmd = s.substring(s.indexOf("override fun onStartCommand"), s.indexOf("override fun onDestroy"))
        val fgIdx = cmd.indexOf("startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)")
        val checkIdx = cmd.indexOf("WorkStopPolicy.shouldStopAfterStart(activeCount.get())")
        assertTrue("startForeground(NOTIF_ID, n, ...) 호출 유지", fgIdx >= 0)
        assertTrue("startForeground 를 먼저, 종료 판단은 그 다음", checkIdx > fgIdx)
        assertTrue(cmd.contains("runningInstance = this"))

        // requestStopIfIdle: 메인 스레드에서 startForeground 완료 + 활성 0 일 때만 스스로 내려간다
        val stopIdle = s.substring(s.indexOf("fun requestStopIfIdle()"), s.indexOf("private fun ensureChannel"))
        assertTrue(stopIdle.contains("mainHandler.post"))
        assertTrue(stopIdle.contains("WorkStopPolicy.canStop(activeCount.get(), foregroundStarted)"))
        assertTrue(stopIdle.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertTrue(stopIdle.contains("stopSelfResult(lastStartId)"))
        assertTrue(s.contains("Handler(Looper.getMainLooper())"))

        // stop() 은 카운트만 내리고 실행 중 인스턴스에 자기 종료를 맡긴다
        val stopFn = s.substring(s.indexOf("fun stop(context: Context"), s.indexOf("fun activeCount()"))
        assertTrue(stopFn.contains("activeCount.updateAndGet { WorkStopPolicy.release(it) }"))
        assertTrue(stopFn.contains("if (left == 0) runningInstance?.requestStopIfIdle()"))
        assertFalse(stopFn.contains("stopSelf("))

        // start(): 앱 UI 가 실제 포그라운드일 때만 startForegroundService()
        val startFn = s.substring(s.indexOf("fun start(context: Context"), s.indexOf("fun stop(context: Context"))
        val gateIdx = startFn.indexOf("if (!NexusApp.isAppInForeground) return")
        val fgsIdx = startFn.indexOf("context.startService(")
        assertTrue("포그라운드 게이트 존재", gateIdx >= 0)
        assertTrue("게이트를 통과한 뒤에만 서비스 시작", fgsIdx > gateIdx)
        assertTrue(startFn.contains("activeCount.incrementAndGet()"))
        // 1.0.52 — 강제 종료 규칙이 붙는 startForegroundService 를 아예 부르지 않고, 카운트를 두 번 내리지 않는다
        assertFalse(startFn.contains("startForegroundService("))
        assertFalse(startFn.contains("decrementAndGet"))
        assertTrue(s.contains("AtomicInteger(0)"))

        // 순수 종료 정책
        assertFalse(WorkStopPolicy.canStop(1, true))
        assertFalse("startForeground 를 마치기 전에는 절대 내리면 안 된다", WorkStopPolicy.canStop(0, false))
        assertTrue(WorkStopPolicy.canStop(0, true))
        assertTrue(WorkStopPolicy.shouldStopAfterStart(0))
        assertTrue(WorkStopPolicy.shouldStopAfterStart(-1))
        assertFalse(WorkStopPolicy.shouldStopAfterStart(1))
    }

    // ─────────── 2. NexusApp 포그라운드 추적 + 3. 워밍업 4초 지연 ───────────

    @Test fun appTracksForegroundAndDelaysNeuralTtsWarmup() {
        val a = appSrc()
        // ActivityLifecycleCallbacks 로 started Activity 수 추적
        assertTrue(a.contains("registerActivityLifecycleCallbacks"))
        assertTrue(a.contains("@Volatile var isAppInForeground: Boolean = false"))
        assertTrue(a.contains("override fun onActivityStarted(activity: Activity)"))
        assertTrue(a.contains("startedActivities.incrementAndGet()"))
        assertTrue(a.contains("isAppInForeground = startedActivities.get() > 0"))
        assertTrue(a.contains("override fun onActivityStopped(activity: Activity)"))
        assertTrue(a.contains("startedActivities.updateAndGet { (it - 1).coerceAtLeast(0) }"))
        assertTrue(a.contains("isAppInForeground = left > 0"))

        // ONNX 오프라인 신경망 TTS 워밍업은 onCreate 즉시가 아니라 4초 지연 + runCatching
        val warm = a.indexOf("speaker.warmUpNeuralTts()")
        assertTrue(warm > 0)
        val before = a.substring((warm - 200).coerceAtLeast(0), warm)
        assertTrue("delay(4_000L) 뒤에 실행", before.contains("delay(4_000L)"))
        assertTrue("runCatching 으로 격리", a.substring((warm - 60).coerceAtLeast(0), warm + 40).contains("runCatching { speaker.warmUpNeuralTts() }"))
        assertFalse("즉시 실행 금지", a.contains("appScope.launch(Dispatchers.IO) { runCatching { speaker.warmUpNeuralTts() } }"))
        assertTrue("ONNX 지연 워밍업은 Dispatchers.IO", a.substring((warm - 200).coerceAtLeast(0), warm).contains("Dispatchers.IO"))

        // cacheDir 자동 청소를 Dispatchers.IO 에서 호출
        assertTrue(a.contains("appScope.launch(Dispatchers.IO) { runCatching { CacheJanitor.sweep(cacheDir) } }"))
    }

    // ─────────── 4. CacheJanitor 12시간 지난 임시 파일 자동 삭제 ───────────

    @Test fun cacheJanitorClassifiesAndRemovesOnlyStaleTempFiles() {
        // 임시 파일 이름 판별
        listOf(
            "tts_1700000000_0.mp3", "tts_1700000000_1.wav", "tts_off_1700000000_0.wav",
            "tts_tc_1700000000_0.wav", "tts_fish_1700000000_0.mp3", "tts_live_1700000000_123_0.mp3",
            "agnes_1700000000.mp4", "camera_capture_1700000000.jpg",
        ).forEach { assertTrue("임시 파일로 인식: $it", CacheJanitor.isTempCacheFile(it)) }
        listOf(
            "settings.json", "tts_notes.txt", "agnes_1700000000.png", "camera_capture_1700000000.png", "voice_model.onnx",
        ).forEach { assertFalse("일반 파일은 유지: $it", CacheJanitor.isTempCacheFile(it)) }

        val now = 1_800_000_000_000L
        val h = 60L * 60L * 1000L
        assertEquals(12L * h, CacheJanitor.MAX_AGE_MS)
        assertTrue(CacheJanitor.isStale("tts_1_0.mp3", now - 13 * h, now))
        assertFalse("정확히 12시간 된 파일은 아직 유지", CacheJanitor.isStale("tts_1_0.mp3", now - 12 * h, now))
        assertFalse(CacheJanitor.isStale("tts_1_0.mp3", now - 1 * h, now))
        assertFalse("임시 파일이 아니면 아무리 오래돼도 유지", CacheJanitor.isStale("settings.json", now - 100 * h, now))

        // 실제 파일 삭제
        val dir = File.createTempFile("nox_cache_", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            val oldTts = File(dir, "tts_1_0.mp3").apply { writeBytes(ByteArray(10)); setLastModified(now - 13 * h) }
            val oldOff = File(dir, "tts_off_1_0.wav").apply { writeBytes(ByteArray(5)); setLastModified(now - 13 * h) }
            val oldAgnes = File(dir, "agnes_1.mp4").apply { writeBytes(ByteArray(5)); setLastModified(now - 20 * h) }
            val freshTts = File(dir, "tts_2_0.mp3").apply { writeBytes(ByteArray(5)); setLastModified(now - 1 * h) }
            val oldKeep = File(dir, "settings.json").apply { writeText("{}"); setLastModified(now - 100 * h) }
            assertEquals(3, CacheJanitor.sweep(dir, now = now))
            assertFalse(oldTts.exists())
            assertFalse(oldOff.exists())
            assertFalse(oldAgnes.exists())
            assertTrue("최근 임시 파일은 유지", freshTts.exists())
            assertTrue("일반 파일은 유지", oldKeep.exists())
            assertEquals(0, CacheJanitor.sweep(dir, now = now))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ─────────── 5. Speaker 재생 직후 임시 오디오 파일 즉시 삭제 ───────────

    @Test fun speakerDeletesPlayedTempAudioImmediately() {
        val sp = speakerSrc()

        // 오프라인 신경망 TTS: playFile 직후 즉시 삭제
        val neural = sp.substring(sp.indexOf("private fun speakNeuralChunks("), sp.indexOf("private fun speakDeviceChunks("))
        val neuralPlay = neural.indexOf("playFile(f, isLast = i == sub.lastIndex, speed = 1f)")
        val neuralDel = neural.indexOf("runCatching { f.delete() }", neuralPlay)
        assertTrue(neuralPlay >= 0)
        assertTrue("오프라인 TTS 재생 직후 삭제", neuralDel > neuralPlay)

        // 클라우드 TTS 공통 파이프라인: playFile 직후 즉시 삭제
        val cloud = sp.substring(sp.indexOf("private fun <T : Any> speakCloudPipeline("), sp.indexOf("private fun speakEleven("))
        val cloudPlay = cloud.indexOf("playFile(f, isLast = i == chunks.lastIndex, speed = speed)")
        val cloudDel = cloud.indexOf("runCatching { f.delete() }", cloudPlay)
        assertTrue(cloudPlay >= 0)
        assertTrue("클라우드 TTS 재생 직후 삭제", cloudDel > cloudPlay)

        // 스트리밍 프리패치 재생기: try/finally 로 취소·오류에도 즉시 삭제
        val live = sp.substring(sp.indexOf("private suspend fun runLivePlayer(play: Channel<LiveAudio>)"), sp.indexOf("suspend fun sayAndWait"))
        val livePlay = live.indexOf("playFile(f, isLast = false, speed = item.speed)")
        val liveDel = live.indexOf("runCatching { f.delete() }", livePlay)
        assertTrue(livePlay >= 0)
        assertTrue(live.contains("try {"))
        assertTrue(live.contains("} finally {"))
        assertTrue("스트리밍 재생도 finally 에서 삭제", liveDel > livePlay)
        assertTrue(live.contains("liveFiles.remove(f)"))
    }

    // ─────────── 6. OS 강제 종료 사유 크래시 로그 ───────────

    @Test fun crashLogReportsOsExitReasons() {
        // Android ApplicationExitInfo 사유 라벨
        assertTrue(CrashLog.reasonLabel(ApplicationExitInfo.REASON_CRASH).contains("REASON_CRASH"))
        assertTrue(CrashLog.reasonLabel(ApplicationExitInfo.REASON_CRASH_NATIVE).contains("REASON_CRASH_NATIVE"))
        assertTrue(CrashLog.reasonLabel(ApplicationExitInfo.REASON_ANR).contains("REASON_ANR"))
        assertTrue(CrashLog.reasonLabel(ApplicationExitInfo.REASON_LOW_MEMORY).contains("REASON_LOW_MEMORY"))
        assertTrue(CrashLog.reasonLabel(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE).contains("REASON_EXCESSIVE_RESOURCE_USAGE"))
        assertTrue(CrashLog.reasonLabel(ApplicationExitInfo.REASON_OTHER).contains("REASON_OTHER"))
        assertTrue(CrashLog.reasonLabel(999).contains("REASON_999"))

        val older = CrashLog.ExitInfo(
            timestamp = 1_700_000_000_000L,
            reason = ApplicationExitInfo.REASON_LOW_MEMORY,
            description = "memory pressure",
        )
        val newer = CrashLog.ExitInfo(
            timestamp = 1_700_000_100_000L,
            reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
            description = "SIGSEGV in libsherpa",
            status = 11,
            processName = "com.nexus.agent",
        )
        val text = CrashLog.formatExitReasons(listOf(older, newer))
        assertTrue(text.contains("OS 강제 종료 기록 (최근 2건)"))
        assertTrue(text.contains("REASON_CRASH_NATIVE"))
        assertTrue(text.contains("SIGSEGV in libsherpa"))
        assertTrue(text.contains("status=11"))
        assertTrue(text.contains("REASON_LOW_MEMORY"))
        assertTrue(text.contains("memory pressure"))
        assertTrue("최신 기록이 먼저 나온다", text.indexOf("REASON_CRASH_NATIVE") < text.indexOf("REASON_LOW_MEMORY"))
        assertEquals("", CrashLog.formatExitReasons(emptyList()))

        // last_crash.txt + OS 기록 합친 리포트
        val tmp = File(System.getProperty("java.io.tmpdir") ?: ".", "nox-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            assertTrue(CrashLog.write(tmp, "=== NOX crash ===\nboom"))
            assertEquals("=== NOX crash ===\nboom", CrashLog.combinedReport(tmp, null))
        } finally {
            tmp.deleteRecursively()
        }

        // Android 11(API 30)+ ActivityManager.getHistoricalProcessExitReasons 최근 5건 조회
        val c = crashSrc()
        assertTrue(c.contains("getHistoricalProcessExitReasons(context.packageName, 0, max)"))
        assertTrue(c.contains("Build.VERSION_CODES.R"))
        assertTrue(c.contains("EXIT_HISTORY_MAX = 5"))
        assertTrue(c.contains("fun readSystemExitReasons(context: Context"))
        assertTrue(c.contains("ApplicationExitInfo.REASON_CRASH_NATIVE"))
        assertTrue(c.contains("ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE"))
        assertTrue(c.contains("ApplicationExitInfo.REASON_OTHER"))

        // 설정 크래시 로그 뷰어에 함께 표시
        val o = otherSrc()
        assertTrue(o.contains("CrashLog.read(app.filesDir)"))
        assertTrue(o.contains("CrashLog.readSystemExitReasons(app)"))
        assertTrue(o.contains("마지막 크래시 로그 보기"))
        assertTrue(o.contains("문제해결 · 크래시 로그"))
    }

    // ─────────── 7. 버전 50 ───────────

    @Test fun versionBumpedTo150() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(82, code)
        assertTrue(props.contains("versionName=1.0.82"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.50"))
        assertTrue(readme.contains("Version150Test.kt"))
        assertTrue(readme.contains("requestStopIfIdle"))
        assertTrue(readme.contains("isAppInForeground"))
        assertTrue(readme.contains("CacheJanitor"))
        assertTrue(readme.contains("warmUpNeuralTts"))
        assertTrue(readme.contains("getHistoricalProcessExitReasons"))
    }
}
