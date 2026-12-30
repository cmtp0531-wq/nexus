package com.nexus.agent

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.AgentTeamEngine
import com.nexus.agent.agent.ProjectMemoryStore
import com.nexus.agent.agent.AgnesClient
import com.nexus.agent.agent.BackgroundWebEngine
import com.nexus.agent.agent.VideoRouter
import com.nexus.agent.agent.ZhipuVideoClient
import com.nexus.agent.ai.ImageRouter
import com.nexus.agent.ai.LocalLlmClient
import com.nexus.agent.ai.ModelCatalog
import com.nexus.agent.ai.ModelRouter
import com.nexus.agent.ai.NanoBananaClient
import com.nexus.agent.data.ChatSessionStore
import com.nexus.agent.data.CrashLog
import com.nexus.agent.data.GemStore
import com.nexus.agent.data.HistoryStore
import com.nexus.agent.data.LibraryStore
import com.nexus.agent.data.LocalModelStore
import com.nexus.agent.data.MemoryStore
import com.nexus.agent.data.OfflineTtsStore
import com.nexus.agent.data.PluginStore
import com.nexus.agent.data.ProjectStore
import com.nexus.agent.data.ScheduleStore
import com.nexus.agent.data.SecureStore
import com.nexus.agent.data.Settings
import com.nexus.agent.data.VaultStore
import com.nexus.agent.device.NoxNotificationListener
import com.nexus.agent.schedule.ScheduleAlarm
import com.nexus.agent.sync.FirebaseSync
import com.nexus.agent.face.FaceProfileStore
import com.nexus.agent.voice.Speaker
import com.nexus.agent.voice.VoiceProfileStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.0.44 — 모든 API 의 1분 지연 근본 수리용 네트워크 튜닝 (순수 Kotlin · 단위 테스트 대상).
 *  - 기숙사 와이파이·모바일 망에서 IPv6(AAAA) 연결이 먹통이면 OkHttp 가 IPv6 타임아웃(30~60초)까지
 *    기다렸다가 IPv4 로 넘어가는 문제를 막기 위해 **IPv4 주소를 먼저** 시도한다.
 *  - 연결 타임아웃을 6초로 줄이고, 연결 풀(12개 · 5분 유지)을 공유해 TLS 핸드셰이크를 재사용한다.
 */
object NetTuning {
    const val CONNECT_TIMEOUT_SEC = 6L
    const val READ_TIMEOUT_SEC = 90L
    const val WRITE_TIMEOUT_SEC = 60L
    const val CALL_TIMEOUT_SEC = 120L
    const val POOL_MAX_IDLE = 12
    const val POOL_KEEP_ALIVE_MIN = 5L

    /** IPv4 주소를 앞으로, IPv6 를 뒤로 정렬한다 (같은 계열 안에서는 순서 유지) */
    fun ipv4First(addresses: List<InetAddress>): List<InetAddress> =
        addresses.sortedBy { if (it is Inet4Address) 0 else 1 }

    /** OkHttp Dns 구현 — IPv4 우선 정렬 */
    val IPV4_FIRST: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = ipv4First(Dns.SYSTEM.lookup(hostname))
    }
}

/**
 * 1.0.50 — cacheDir 에 쌓이기만 하던 TTS·동영상·카메라 임시 파일을 12시간 지나면 자동 삭제한다.
 * 이름 판별([isTempCacheFile])·만료 판별([isStale])은 순수 함수라 단위 테스트 대상이다.
 *  대상: tts_*.mp3 · tts_*.wav · tts_off_* · tts_tc_* · tts_fish_* · agnes_*.mp4 · camera_capture_*.jpg
 */
object CacheJanitor {
    const val MAX_AGE_MS = 12L * 60L * 60L * 1000L
    private val STALE_PREFIXES = listOf("tts_off_", "tts_tc_", "tts_fish_")
    private val AUDIO_EXTS = listOf(".mp3", ".wav")

    /** 지워도 되는 임시 파일 이름인가 */
    fun isTempCacheFile(name: String): Boolean {
        val n = name.lowercase()
        if (n.startsWith("tts_") && AUDIO_EXTS.any { n.endsWith(it) }) return true
        if (STALE_PREFIXES.any { n.startsWith(it) }) return true
        if (n.startsWith("agnes_") && n.endsWith(".mp4")) return true
        if (n.startsWith("camera_capture_") && n.endsWith(".jpg")) return true
        return false
    }

    /** 임시 파일이고 마지막 수정 뒤 [maxAgeMs] 가 지났으면 true */
    fun isStale(name: String, lastModified: Long, now: Long, maxAgeMs: Long = MAX_AGE_MS): Boolean =
        isTempCacheFile(name) && now - lastModified > maxAgeMs

    /** [dir] 안에서 [maxAgeMs] 지난 임시 파일을 지우고 삭제한 개수를 돌려준다 */
    fun sweep(dir: File, now: Long = System.currentTimeMillis(), maxAgeMs: Long = MAX_AGE_MS): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (f in files) {
            if (!f.isFile) continue
            if (!isStale(f.name, f.lastModified(), now, maxAgeMs)) continue
            if (runCatching { f.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }
}

/** 앱 전체에서 하나만 쓰는 객체들을 묶어 둔다. */
class NexusApp : Application() {

    /**
     * 1.0.46 — 백그라운드 코루틴(TTS·다운로드·네트워크)에서 터진 예외로 앱 프로세스가 죽지 않게
     * `CoroutineExceptionHandler` 를 붙이고 `filesDir/last_crash.txt` 에 원인을 기록한다.
     */
    private val appCrashHandler = CoroutineExceptionHandler { _, t ->
        runCatching { CrashLog.write(filesDir, CrashLog.format("coroutine", t)) }
    }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + appCrashHandler)

    /** 1.0.36 — 반복 화면 로컬 액션 캐시 (목표+패키지+signature LRU 40건 · 위험 동작 제외) */
    val actionCache = com.nexus.agent.agent.ActionRouteCache()

    /** 1.0.22 — 전체 화면 라이브 음성 통화가 열려 있는지 (AgentEngine 이 짧은 구어체 답변·자동 재듣기에 쓴다) */
    @Volatile var voiceCallActive: Boolean = false

    /**
     * 1.0.80 — 2-트랙 분리: 작업처리 AI(백그라운드 워커)가 실행 중인지.
     *  - true 인 동안 AgentEngine 은 말하는 AI(통화 트랙)의 스피커를 건드리지 않는다(중간에 stop/발화 금지).
     *  - 결과는 작업처리 AI 완료 후 말하는 AI 가 "아까 시킨 거 완료됐어." 로 보고한다.
     */
    @Volatile var voiceWorkerTrack: Boolean = false

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // 1.0.44 — IPv4 우선 DNS · 6초 연결 타임아웃 · 연결 풀 12개/5분 재사용으로 1분 딜레이 제거
            .dns(NetTuning.IPV4_FIRST)
            .connectionPool(ConnectionPool(NetTuning.POOL_MAX_IDLE, NetTuning.POOL_KEEP_ALIVE_MIN, TimeUnit.MINUTES))
            .connectTimeout(NetTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(NetTuning.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(NetTuning.WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(NetTuning.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    lateinit var settings: Settings; private set
    lateinit var secure: SecureStore; private set
    /** 1.0.37 — 피클식 암호화 로그인 금고 (SecureStore AES-GCM) */
    lateinit var vault: VaultStore; private set
    /** 1.0.37 — 숨겨진 백그라운드 웹 자동화 엔진 (화면 방해 없는 WebView) */
    lateinit var backgroundWeb: BackgroundWebEngine; private set
    lateinit var history: HistoryStore; private set
    lateinit var sessionStore: ChatSessionStore; private set
    lateinit var memory: MemoryStore; private set
    lateinit var catalog: ModelCatalog; private set
    lateinit var router: ModelRouter; private set
    /** 1.0.40 — 온디바이스 로컬 AI 모델 저장소(filesDir/local_models) */
    lateinit var localModels: LocalModelStore; private set
    /** 1.0.42 — 오프라인 한국어 신경망 TTS 모델 저장소(filesDir/offline_tts/supertonic-3) */
    lateinit var offlineTts: OfflineTtsStore; private set
    /** 1.0.40 — 온디바이스 로컬 AI 추론 클라이언트 (MediaPipe tasks-genai) */
    lateinit var localLlm: LocalLlmClient; private set
    lateinit var speaker: Speaker; private set
    /** 1.0.41 — 내 목소리 특징 프로필 (3초 녹음 등록 · 상시 대기 화자 분석) */
    lateinit var voiceProfile: VoiceProfileStore; private set
    /** 1.0.63 — 내 얼굴 학습 프로필 (5컷 온디바이스 학습 · 자체 얼굴인식 잠금) */
    lateinit var faceProfile: FaceProfileStore; private set
    lateinit var agent: AgentEngine; private set
    lateinit var sync: FirebaseSync; private set

    // ── 1.0.23 새 저장소 ──
    lateinit var library: LibraryStore; private set
    lateinit var projects: ProjectStore; private set
    lateinit var schedules: ScheduleStore; private set
    lateinit var plugins: PluginStore; private set
    lateinit var agnes: AgnesClient; private set
    /** 1.0.33 — Zhipu CogVideoX-Flash 무료 동영상 폴백 클라이언트 */
    lateinit var zhipu: ZhipuVideoClient; private set
    /** 1.0.33 — 동영상 생성 라우터 (Agnes 우선 → 503·실패·키 없음 시 Zhipu 자동 폴백) */
    lateinit var videoRouter: VideoRouter; private set
    /** 1.0.25 — 나노바나나 이미지 생성 클라이언트 */
    lateinit var nano: NanoBananaClient; private set
    /** 1.0.26 — 무료 이미지 엔진(Cloudflare FLUX · Pollinations) 통합 라우터 */
    lateinit var imageRouter: ImageRouter; private set
    /** 1.0.25 — 제미나이 Gem 스타일 커스텀 에이전트 저장소 */
    lateinit var gems: GemStore; private set
    /** 1.0.34 — 자동화 멀티 에이전트 협업실 엔진 */
    lateinit var team: AgentTeamEngine; private set
    /** 1.0.75 — 실행·시각 검증에서 얻은 코딩 실패 교훈 저장소 (ProjectMemory) */
    lateinit var codingMemory: ProjectMemoryStore; private set
    /** 1.0.35 — 사이드바 `이미지` 화면 대화형 이미지 세션 (제미나이식) */
    lateinit var imageChat: com.nexus.agent.agent.ImageChatStore; private set
    /** 1.0.36 — 사이드바 `동영상` 화면 대화형 동영상 세션 (제미나이식) */
    lateinit var videoChat: com.nexus.agent.agent.VideoChatStore; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        // 1.0.52 — 로컬 AI 전용 프로세스(:localai)에서는 앱의 저장소·음성·동기화를 띄우지 않는다
        if (getProcessName() != packageName) return
        // 1.0.50 — 앱 UI 가 실제로 포그라운드인지(started Activity 수 > 0)를 추적한다.
        //          AgentWorkService 가 백그라운드에서 startForegroundService() 를 불러 OS 에 즉사당하지 않도록 하는 판단 기준.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                startedActivities.incrementAndGet()
                isAppInForeground = startedActivities.get() > 0
                // 1.0.85 — NOX 앱이 앞으로 나오면 앱 모양 플로팅 버튼을 숨긴다 (타자 치는 손가락에 잘못 눌리지 않게)
                runCatching { com.nexus.agent.voice.AlwaysOnVoiceService.refreshFloatingOverlay() }
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                val left = startedActivities.updateAndGet { (it - 1).coerceAtLeast(0) }
                isAppInForeground = left > 0
                // 1.0.85 — 앱이 뒤로 가면 앱 모양 플로팅 버튼을 다시 띄운다
                runCatching { com.nexus.agent.voice.AlwaysOnVoiceService.refreshFloatingOverlay() }
                // 1.0.77 — 앱이 완전히 백그라운드로 가면 대기 중인 설정·API 키 업로드를 지금 바로 올린다
                if (left == 0) runCatching { if (::sync.isInitialized) sync.onBackground() }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        // 1.0.46 — 전역 UncaughtExceptionHandler: 마지막 크래시 시각·스택트레이스를 filesDir/last_crash.txt 에 저장한 뒤 기존 핸들러로 넘긴다
        runCatching {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching { CrashLog.write(filesDir, CrashLog.format("thread", throwable, threadName = thread.name)) }
                previous?.uncaughtException(thread, throwable)
            }
        }
        settings = Settings(this)
        secure = SecureStore(this)
        vault = VaultStore(secure)
        history = HistoryStore(this)
        sessionStore = ChatSessionStore(this)
        memory = MemoryStore(this)
        localModels = LocalModelStore(this)
        offlineTts = OfflineTtsStore(this)
        localLlm = LocalLlmClient(this)
        catalog = ModelCatalog(this)
        router = ModelRouter(this)
        router.watchNetwork()
        speaker = Speaker(this)
        // 1.0.50 — 앱 시작 시 cacheDir 의 12시간 지난 TTS·동영상·카메라 임시 파일 자동 삭제 (저장공간 누적·캐시 꼬임 방지)
        appScope.launch(Dispatchers.IO) { runCatching { CacheJanitor.sweep(cacheDir) } }
        // 1.0.44 — 오프라인 신경망 TTS 모델이 설치돼 있으면 ONNX 세션을 미리 로드해 첫 소리 지연을 줄인다
        // 1.0.50 — 앱 초기 기동 직후 ONNX 네이티브 메모리 급증·충돌을 막기 위해 4초 뒤로 미룬다 (runCatching 으로 예외도 격리)
        appScope.launch(Dispatchers.IO) {
            delay(4_000L)
            runCatching { speaker.warmUpNeuralTts() }
        }
        voiceProfile = VoiceProfileStore(this)
        faceProfile = FaceProfileStore(this)
        library = LibraryStore(this)
        projects = ProjectStore(this)
        schedules = ScheduleStore(this)
        plugins = PluginStore(this)
        agnes = AgnesClient(this)
        zhipu = ZhipuVideoClient(this)
        videoRouter = VideoRouter(this, zhipu)
        nano = NanoBananaClient(this)
        imageRouter = ImageRouter(this, nano)
        gems = GemStore(this)
        codingMemory = ProjectMemoryStore(File(filesDir, "nexus_coding_lessons.json"))
        imageChat = com.nexus.agent.agent.ImageChatStore(this)
        videoChat = com.nexus.agent.agent.VideoChatStore(this)
        agent = AgentEngine(this)
        backgroundWeb = BackgroundWebEngine(this, http) { settings.remoteBrowserUrl }
        team = AgentTeamEngine(this)
        sync = FirebaseSync(this)
        // 설정·API 키가 바뀔 때마다 같은 계정의 다른 기기로 자동 동기화 (로그인 전이면 로컬에만 반영)
        settings.onChange = { sync.scheduleUpload() }
        secure.onChange = { sync.scheduleUpload() }
        // 1.0.56 — 같은 계정이면 플러그인 상태 · 암호화 금고 · 대화 기록도 E2E 암호화로 동기화
        plugins.onChange = { sync.onPluginsChanged() }
        vault.onChange = { sync.onVaultChanged() }
        sessionStore.onChange = { sync.onHistoryChanged() }
        // 1.0.57 — 사용자 기억·기억 범위도 같은 계정에 E2E 암호화로 동기화
        memory.onChange = { sync.onMemoryChanged() }
        settings.onMemoryScopeChange = { sync.onMemoryScopeChanged() }
        // 1.0.65 — 자체 얼굴인식 프로필 · 내 목소리 프로필도 계정별 E2E 암호화 동기화
        faceProfile.onChange = { sync.onFaceProfileChanged() }
        voiceProfile.onChange = { sync.onVoiceProfileChanged() }
        sync.start()
        // 예약 알림 채널 + 켜진 예약 알람 다시 걸기 (앱 업데이트·강제 종료 후 알람이 사라지는 것 대비)
        runCatching { ScheduleAlarm.ensureChannel(this) }
        // 1.0.97 — 카톡식 답장 알림 채널(IMPORTANCE_HIGH) 미리 생성
        runCatching { com.nexus.agent.agent.ReplyNotifier.ensureChannel(this) }
        runCatching { ScheduleAlarm.rescheduleAll(this, schedules) }
        // 1.0.37 — 알림 감시: 놓친 중요 알림(15분 넘게 안 지운 알림)만 앱 내 채팅에 조용히 브리핑한다 (설정 토글 notificationWatch)
        appScope.launch {
            NoxNotificationListener.importantFlow.collect { n ->
                if (settings.notificationWatch) runCatching { agent.onImportantNotification(n) }
            }
        }
        // 1.0.48 — 여러 건이 한꺼번에 올라와도 말풍선 도배 없이 1개의 묶음 브리핑으로만 전달
        appScope.launch {
            NoxNotificationListener.briefingFlow.collect { list ->
                if (settings.notificationWatch) runCatching { agent.onMissedNotifications(list) }
            }
        }
        // 1.0.46 — 새 알림이 오자마자 실시간으로 말하지 않는다. 1분마다 확인해 15분 넘게 지워지지 않은 놓친 중요 알림만 브리핑
        appScope.launch {
            while (true) {
                delay(60_000L)
                if (settings.notificationWatch) runCatching { NoxNotificationListener.flushDue() }
            }
        }
    }

    companion object {
        lateinit var instance: NexusApp
            private set

        /** 1.0.50 — 앱 UI 가 실제로 포그라운드에 있는지 (started Activity 수 > 0). 백그라운드에서 startForegroundService 금지 판단에 쓴다 */
        @Volatile var isAppInForeground: Boolean = false
            private set
        private val startedActivities = AtomicInteger(0)

        /** 1.0.97 — 지금 보고 있는 화면 이름(NexusRoot 가 갱신). 답장 알림을 띄울지 판단하는 데 쓴다 */
        @Volatile var activeScreenName: String = "HOME"
        /** 1.0.97 — 홈 화면에서 지금 보고 있는 대화방 id (홈이 아니면 -1) */
        @Volatile var viewingHomeSessionId: Long = -1L
    }
}
