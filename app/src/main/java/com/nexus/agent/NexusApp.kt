package com.nexus.agent

import android.app.Application
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.ai.ModelCatalog
import com.nexus.agent.ai.ModelRouter
import com.nexus.agent.data.HistoryStore
import com.nexus.agent.data.MemoryStore
import com.nexus.agent.data.SecureStore
import com.nexus.agent.data.Settings
import com.nexus.agent.voice.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 앱 전체에서 하나만 쓰는 객체들을 묶어 둔다. */
class NexusApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
    lateinit var memory: MemoryStore; private set
    lateinit var catalog: ModelCatalog; private set
    lateinit var router: ModelRouter; private set
    lateinit var speaker: Speaker; private set
    lateinit var agent: AgentEngine; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        secure = SecureStore(this)
        history = HistoryStore(this)
        memory = MemoryStore(this)
        catalog = ModelCatalog(this)
        router = ModelRouter(this)
        speaker = Speaker(this)
        agent = AgentEngine(this)
    }

    companion object {
        lateinit var instance: NexusApp
            private set
    }
}
