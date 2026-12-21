package com.nexus.agent

import android.app.Application
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.AgentTeamEngine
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
import com.nexus.agent.voice.Speaker
import com.nexus.agent.voice.VoiceProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 앱 전체에서 하나만 쓰는 객체들을 묶어 둔다. */
class NexusApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 1.0.36 — 반복 화면 로컬 액션 캐시 (목표+패키지+signature LRU 40건 · 위험 동작 제외) */
    val actionCache = com.nexus.agent.agent.ActionRouteCache()

    /** 1.0.22 — 전체 화면 라이브 음성 통화가 열려 있는지 (AgentEngine 이 짧은 구어체 답변·자동 재듣기에 쓴다) */
    @Volatile var voiceCallActive: Boolean = false

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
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
    /** 1.0.35 — 사이드바 `이미지` 화면 대화형 이미지 세션 (제미나이식) */
    lateinit var imageChat: com.nexus.agent.agent.ImageChatStore; private set
    /** 1.0.36 — 사이드바 `동영상` 화면 대화형 동영상 세션 (제미나이식) */
    lateinit var videoChat: com.nexus.agent.agent.VideoChatStore; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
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
        speaker = Speaker(this)
        voiceProfile = VoiceProfileStore(this)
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
        imageChat = com.nexus.agent.agent.ImageChatStore(this)
        videoChat = com.nexus.agent.agent.VideoChatStore(this)
        agent = AgentEngine(this)
        backgroundWeb = BackgroundWebEngine(this, http) { settings.remoteBrowserUrl }
        team = AgentTeamEngine(this)
        sync = FirebaseSync(this)
        // 설정·API 키가 바뀔 때마다 같은 계정의 다른 기기로 자동 동기화 (로그인 전이면 로컬에만 반영)
        settings.onChange = { sync.scheduleUpload() }
        secure.onChange = { sync.scheduleUpload() }
        sync.start()
        // 예약 알림 채널 + 켜진 예약 알람 다시 걸기 (앱 업데이트·강제 종료 후 알람이 사라지는 것 대비)
        runCatching { ScheduleAlarm.ensureChannel(this) }
        runCatching { ScheduleAlarm.rescheduleAll(this, schedules) }
        // 1.0.37 — 알림 감시: 중요 알림이 오면 앱 내 브리핑/채팅에 띄운다 (설정 토글 notificationWatch)
        appScope.launch {
            NoxNotificationListener.importantFlow.collect { n ->
                if (settings.notificationWatch) runCatching { agent.onImportantNotification(n) }
            }
        }
    }

    companion object {
        lateinit var instance: NexusApp
            private set
    }
}
