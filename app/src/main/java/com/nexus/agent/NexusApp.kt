package com.nexus.agent

import android.app.Application
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.ai.ModelCatalog
import com.nexus.agent.ai.ModelRouter
import com.nexus.agent.data.ChatSessionStore
import com.nexus.agent.data.HistoryStore
import com.nexus.agent.data.MemoryStore
import com.nexus.agent.data.SecureStore
import com.nexus.agent.data.Settings
import com.nexus.agent.sync.FirebaseSync
import com.nexus.agent.voice.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 앱 전체에서 하나만 쓰는 객체들을 묶어 둔다. */
class NexusApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
    lateinit var history: HistoryStore; private set
    lateinit var sessionStore: ChatSessionStore; private set
    lateinit var memory: MemoryStore; private set
    lateinit var catalog: ModelCatalog; private set
    lateinit var router: ModelRouter; private set
    lateinit var speaker: Speaker; private set
    lateinit var agent: AgentEngine; private set
    lateinit var sync: FirebaseSync; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        secure = SecureStore(this)
        history = HistoryStore(this)
        sessionStore = ChatSessionStore(this)
        memory = MemoryStore(this)
        catalog = ModelCatalog(this)
        router = ModelRouter(this)
        speaker = Speaker(this)
        agent = AgentEngine(this)
        sync = FirebaseSync(this)
        // 설정·API 키가 바뀔 때마다 같은 계정의 다른 기기로 자동 동기화 (로그인 전이면 로컬에만 반영)
        settings.onChange = { sync.scheduleUpload() }
        secure.onChange = { sync.scheduleUpload() }
        sync.start()
    }

    companion object {
        lateinit var instance: NexusApp
            private set
    }
}
