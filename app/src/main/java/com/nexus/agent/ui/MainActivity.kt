package com.nexus.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.IntOffset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.Role
import com.nexus.agent.data.ChatSession
import com.nexus.agent.face.FaceLockPolicy
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.SpeechInput
import com.nexus.agent.voice.SpeechTuning
import com.nexus.agent.voice.SpeakerGate
import com.nexus.agent.voice.VoiceSpeakerGate
import com.nexus.agent.data.AccountAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 화면 목록. depth 는 전환 애니메이션 방향을 정하는 데 쓴다. (1.0.23 — 12대 메뉴) */
enum class Screen(val title: String, val depth: Int) {
    HOME("NOX", 0),
    SETTINGS("설정", 1),
    MODELS("AI 엔진", 2),
    DEVICE("권한", 2),
    PREFS("음성·동작", 2),
    // 1.0.63 — 자체 얼굴 학습·인식 전용 화면 (OS 생체인증과 별개)
    FACE_ENROLL("내 얼굴 학습", 2),
    // 1.0.67 — 내 목소리 5단계 학습·실시간 테스트 전용 화면
    VOICE_ENROLL("내 목소리 학습", 2),
    MEMORY("기억", 2),
    HISTORY("기록", 2),
    TASKS("작업 단계", 2),
    // 1.0.120 — 최근 실행 이벤트(도구·차단·오류·모델 역할) 150건을 보는 진단 로그 화면
    DIAGNOSTICS("진단 로그", 2),
    CLOUD("구글 계정 · 원격 제어", 2),
    CODE("아티팩트 편집", 1),
    ARTIFACTS("아티팩트 보관함", 1),
    SEARCH("채팅 검색", 1),
    PROJECTS("프로젝트", 1),
    LIBRARY("라이브러리", 1),
    VIDEO("동영상", 1),
    IMAGE("이미지", 1),
    AGENT("에이전트", 1),
    SCHEDULES("예약", 1),
    PLUGINS("플러그인", 1),
    // 1.0.34 — 젠스파크식 멀티 에이전트 협업실
    AUTOMATION("자동화", 1),
    // 1.0.76 — 110+ 스킬 카탈로그 브라우저
    SKILLS("스킬", 1);

    val parent: Screen get() = when (this) {
        HOME, SETTINGS, CODE, ARTIFACTS, SEARCH, PROJECTS, LIBRARY, VIDEO, IMAGE, AGENT, SCHEDULES, PLUGINS, AUTOMATION, SKILLS -> HOME
        else -> SETTINGS
    }
}

class MainActivity : FragmentActivity() {

    val app: NexusApp get() = application as NexusApp

    /** 화면이 다시 보일 때마다 올라간다 (권한 상태 새로 읽기용) */
    val resumeTick = mutableIntStateOf(0)
    val listening = mutableStateOf(false)
    val partial = mutableStateOf("")
    /** 마이크 소리 크기 0~1 */
    val level = mutableFloatStateOf(0f)
    /** 1.0.22 — 전체 화면 라이브 음성 통화 상태 */
    val callActive = mutableStateOf(false)
    val callMuted = mutableStateOf(false)
    val callNotice = mutableStateOf("")
    /** 1.0.24 — 라이브 통화 + 카메라 통합: 카메라가 켜져 있는지와 지금 비추는 화면의 최신 고해상도 JPEG 프레임(Base64) */
    val callCameraOn = mutableStateOf(false)
    @Volatile var callFrameJpegB64: String? = null

    /** 1.0.41 — 얼굴인식·생체인증 앱 잠금 상태와 안내 문구 */
    val locked = mutableStateOf(false)
    val lockNotice = mutableStateOf("")
    /** 1.0.63 — 이번 잠금을 OS 생체인증 대신 자체 학습 얼굴 카메라로 풀지 여부 */
    val customFaceLock = mutableStateOf(false)
    private var lockPrompting = false
    private var backgroundedAt = 0L
    /** 1.0.41 — 상시 마이크 대기가 깨운 경우 잠금 해제 뒤 바로 듣기 시작 */
    private var pendingVoiceWake = false
    /** 1.0.56 — 호출어 뒤에 이어진 명령 ("헤이 녹스 오늘 날씨 어때" → "오늘 날씨 어때"). 비어 있으면 음성 듣기 시작 */
    private var pendingVoiceQuery = ""

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var speech: SpeechInput
    private var pendingListen = false
    /** 1.0.80 — 통화 중 말 중간 끊기(Barge-in) 감시기: AI 가 말하는 동안 마이크를 계속 열어 둔다 */
    private var bargeInMonitor: com.nexus.agent.voice.BargeInMonitor? = null

    /** 1.0.97 — 답장 알림을 탭했을 때 열 대화방 id. NexusRoot 가 읽어 switchSession + HOME 이동 후 비운다 */
    val pendingReplySession = mutableStateOf<Long?>(null)

    /** 1.0.65 — 내 목소리만 듣기: SpeechRecognizer 전에 짧게 화자 확인하는 게이트 */
    private val gateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var gateJob: Job? = null
    private val speakerGate by lazy { SpeakerGate(this, app.voiceProfile, { app.settings.voiceOnlyFilterEnabled }) }

    /**
     * 1.0.28 — 오류·발화 뒤 자동 재시작 예약.
     * 새 startListening() · stopListening() · endVoiceCall() 때 반드시 취소해
     * Speaker.listenRequests 와 onError 타이머가 겹쳐 마이크가 두 번 켜지는 현상을 막는다.
     */
    private val restartListenRunnable = Runnable { restartListeningIfAllowed() }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingListen) startListening()
        else if (!granted) toast("마이크 권한이 없어 음성 입력을 쓸 수 없습니다")
        pendingListen = false
    }

    val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        resumeTick.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 1.0.120 — 작업 중 화면 유지·최저 밝기 제어용 현재 Activity 참조
        current = java.lang.ref.WeakReference(this)
        // 1.0.97 — 답장 알림을 눌러 앱이 열린 경우 그 채팅방으로 이동
        handleReplyNotificationIntent(intent)
        // 1.0.56 — 호출어로 깨어난 경우 잠금화면 위에서도 바로 보이고 화면이 켜지게
        if (intent?.action == AlwaysOnVoiceService.ACTION_WAKE) showOnLockScreen()
        speech = SpeechInput(
            this,
            onPartial = { partial.value = it },
            onResult = { text ->
                partial.value = ""; callNotice.value = ""
                cancelRestartListen()
                // 1.0.22 — 라이브 통화 중에는 짧은 구어체 답변 경로로 보낸다
                // 1.0.24 — 통화 중 카메라가 켜져 있으면 그 순간의 고해상도 프레임을 함께 보내 비전 모델이 책·문제를 읽게 한다
                // 1.0.81 — 음성인식(STT)으로 들어온 발화는 통화 중이 아니어도 submitVoice 로 보내 맥락 교정(토글)을 적용한다
                if (callActive.value) app.agent.submitVoice(text, if (callCameraOn.value) callFrameJpegB64 else null) else app.agent.submitVoice(text)
            },
            onListening = { listening.value = it; listeningActive = it },
            onError = { msg, code ->
                partial.value = ""; level.floatValue = 0f
                // 1.0.74 — 시작 실패가 동기로 바로 올 때도 "듣는 중" 상태가 남지 않게 한다
                listening.value = false; listeningActive = false
                val silence = SpeechTuning.isSilenceError(code)
                val fatal = SpeechTuning.isFatalBindingError(code)
                if (callActive.value) {
                    // 1.0.28 — 치명적 바인딩 오류(ERROR_RECOGNIZER_BUSY / ERROR_CLIENT)는 인식기를 버리고(destroy → null)
                    //           여유 있는 지연(750ms) 뒤 새로 시작한다.
                    //           ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT 은 오류 알림 없이 조용히 다시 듣는다.
                    if (fatal) speech.reset()
                    callNotice.value = if (silence) "" else msg
                    val delayMs = when {
                        fatal -> RETRY_DELAY_FATAL_MS
                        silence -> RETRY_DELAY_SILENCE_MS
                        else -> RETRY_DELAY_ERROR_MS
                    }
                    if (canAutoRestart()) scheduleRestartListen(delayMs)
                } else app.agent.addChat(ChatItem(Role.SYSTEM, msg))
            },
            onLevel = { level.floatValue = it },
        )
        // 1.0.74 — 첫 startListening 때 SpeechRecognizer 생성(binder 연결)로 지체되지 않게 미리 만들어 둔다
        runCatching { speech.prime() }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            NexusTheme {
                LaunchedEffect(Unit) {
                    app.speaker.listenRequests.collect {
                        // 1.0.89 — "왜 채팅하다가 자꾸 마이크켜지냐고" 수리: 답변 뒤 자동 재듣기(음성인식)는 통화 중일 때만 허용.
                        //          일반 채팅 화면에서는 절대 마이크를 자동으로 켜지 않는다 (상시 마이크 호출어 대기와 별개).
                        if (!callActive.value) return@collect
                        // 1.0.71 — 서비스 내부 연속 음성통화가 듣고 있을 때는 앱이 마이크를 겹쳐 잡지 않는다
                        if (AlwaysOnVoiceService.isContinuousCallActive()) return@collect
                        if (!callMuted.value) startListening()
                    }
                }
                // 1.0.80 — 통화 중 말 중간 끊기(Barge-in): AI 가 말하는 동안 마이크를 열어 두고 사용자 발화가 감지되면 즉시 발화를 끊는다
                LaunchedEffect(Unit) {
                    app.speaker.speaking.collect { speaking ->
                        if (speaking && callActive.value && !callMuted.value) startBargeInMonitor() else stopBargeInMonitor()
                    }
                }
                NexusRoot(this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        resumed = true
        app.router.prewarm()
        app.sync.onForeground()
        // 1.0.41 — 앱 시작·백그라운드 복귀 시 얼굴인식 잠금 오버레이 + 생체인증 프롬프트
        // 1.0.63 — 자체 학습 얼굴인식 잠금이 켜져 있고 등록된 얼굴이 있으면 그 잠금을 우선 사용한다
        // 1.0.66 — 로그인한 계정이 없으면(게스트 · 첫 실행 · 로그아웃) Face ID/생체 잠금을 절대 띄우지 않는다
        val bgMs = backgroundedAt.takeIf { it > 0L }?.let { System.currentTimeMillis() - it } ?: Long.MAX_VALUE
        val lockAllowed = AccountAccess.lockAllowed(app.sync.account.value)
        val customFaceActive = lockAllowed && FaceLockPolicy.shouldUseCustomFace(app.settings.customFaceLockEnabled, app.faceProfile.hasProfile())
        if (customFaceActive && LockPolicy.shouldLockOnResume(true, locked.value, bgMs)) lockApp()
        else if (lockAllowed && LockPolicy.shouldLockOnResume(app.settings.biometricLock, locked.value, bgMs)) lockApp()
        else if ((!lockAllowed || (!customFaceActive && !app.settings.biometricLock)) && locked.value) { locked.value = false; customFaceLock.value = false }
        // 1.0.41 — 상시 마이크 대기 설정·마이크 권한에 맞춰 서비스를 유지/종료한다
        runCatching { AlwaysOnVoiceService.sync(this) }
        // 1.0.85 — 시선 마우스 설정이 켜져 있으면 서비스를 유지/시작하고, 꺼져 있으면 종료한다
        runCatching { com.nexus.agent.gaze.GazeCursorService.sync(this) }
        // 1.0.88 — 공중 손 제스처 설정이 켜져 있으면 서비스를 유지/시작한다 (시선 마우스와는 마지막에 켠 쪽만)
        runCatching { com.nexus.agent.hand.HandAirService.sync(this) }
        // 1.0.41 — 상시 대기가 깨운 앱이면(잠금이 풀린 상태) 바로 듣기 시작
        handleWakeIntent(intent)
        tryConsumeVoiceWake()
    }

    override fun onPause() {
        resumed = false
        backgroundedAt = System.currentTimeMillis()
        // 1.0.77 — 화면을 벗어나기 직전에 대기 중인 설정·API 키 업로드를 즉시 flush
        runCatching { app.sync.flushPendingUpload() }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleReplyNotificationIntent(intent)
        handleWakeIntent(intent)
        tryConsumeVoiceWake()
    }

    /** 1.0.97 — 답장 알림 인텐트에서 EXTRA_SESSION_ID 를 읽어 두고 한 번만 쓰이도록 지운다 */
    private fun handleReplyNotificationIntent(intent: Intent?) {
        val sid = com.nexus.agent.agent.ReplyPolicy.sessionFromIntent(intent)
        if (sid > 0L) {
            pendingReplySession.value = sid
            intent?.removeExtra(com.nexus.agent.agent.ReplyNotifier.EXTRA_SESSION_ID)
        }
    }

    private fun handleWakeIntent(intent: Intent?) {
        if (intent?.action == AlwaysOnVoiceService.ACTION_WAKE) {
            showOnLockScreen()
            lastWakeHandledAt = android.os.SystemClock.elapsedRealtime()
            pendingVoiceWake = true
            pendingVoiceQuery = intent.getStringExtra(AlwaysOnVoiceService.EXTRA_INITIAL_QUERY).orEmpty().trim()
            // 한 번 처리한 깨우기 액션이 다음 onResume 에서 다시 소비되지 않게 지운다
            intent.action = ""
            intent.removeExtra(AlwaysOnVoiceService.EXTRA_INITIAL_QUERY)
        }
    }

    /** 1.0.56 — 잠금화면 위 표시 · 화면 켜짐 (API 27+ setShowWhenLocked/setTurnScreenOn, 하위 호환 window 플래그) */
    private fun showOnLockScreen() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
    }

    private fun tryConsumeVoiceWake() {
        if (!pendingVoiceWake || locked.value) return
        pendingVoiceWake = false
        val query = pendingVoiceQuery
        pendingVoiceQuery = ""
        // 1.0.56 — 호출어 뒤에 명령이 붙어 있으면 바로 에이전트에 보내고, 호출어만 불렀으면 음성 듣기를 시작한다
        if (query.isNotBlank()) {
            if (!callActive.value && !app.agent.state.value.running) app.agent.submit(query)
            return
        }
        if (!callActive.value && !app.agent.state.value.running) startListening()
    }

    /** 1.0.41 — 잠금 오버레이를 띄우고 생체인증 프롬프트를 요청한다 */
    fun lockApp() {
        // 1.0.66 — 게스트(로그아웃 · 첫 실행) 상태에서는 Face ID/생체 잠금을 절대 띄우지 않는다
        if (!AccountAccess.lockAllowed(app.sync.account.value)) {
            locked.value = false
            customFaceLock.value = false
            return
        }
        val effective = FaceLockPolicy.lockOnResumeEnabled(
            app.settings.biometricLock, app.settings.customFaceLockEnabled, app.faceProfile.hasProfile(),
        )
        if (!effective) { locked.value = false; customFaceLock.value = false; return }
        locked.value = true
        // 1.0.63 — 자체 학습 얼굴인식 잠금이 활성(켜짐 + 등록된 얼굴 있음)이면 OS 생체인증 대신 카메라 잠금 화면을 띄운다
        if (FaceLockPolicy.shouldUseCustomFace(app.settings.customFaceLockEnabled, app.faceProfile.hasProfile())) {
            customFaceLock.value = true
            lockNotice.value = ""
            return
        }
        customFaceLock.value = false
        requestUnlock()
    }

    /** 1.0.63 — 자체 학습 얼굴인식으로 잠금이 풀렸을 때 */
    fun onCustomFaceUnlocked() {
        locked.value = false
        customFaceLock.value = false
        backgroundedAt = 0L
        lockPrompting = false
        lockNotice.value = ""
        tryConsumeVoiceWake()
    }

    /** 1.0.41 — 얼굴인식·생체인증·기기 화면 잠금으로 잠금 해제 */
    fun requestUnlock() {
        if (lockPrompting) return
        // 1.0.63 — 자체 학습 얼굴인식 잠금 중에는 카메라 잠금 화면이 직접 해제한다
        if (FaceLockPolicy.shouldUseCustomFace(app.settings.customFaceLockEnabled, app.faceProfile.hasProfile()) && locked.value) {
            customFaceLock.value = true
            return
        }
        if (!BiometricLock.canAuthenticate(this)) {
            // 기기에 화면 잠금이 전혀 없으면 해제할 수 없으므로 앱이 먹통이 되지 않게 안내만 하고 통과시킨다
            locked.value = false
            backgroundedAt = 0L
            lockNotice.value = ""
            toast(BiometricLock.UNAVAILABLE_MESSAGE)
            tryConsumeVoiceWake()
            return
        }
        lockPrompting = true
        lockNotice.value = ""
        BiometricLock.prompt(
            this,
            onSuccess = {
                lockPrompting = false
                locked.value = false
                backgroundedAt = 0L
                lockNotice.value = ""
                tryConsumeVoiceWake()
            },
            onError = { msg ->
                lockPrompting = false
                lockNotice.value = msg.ifBlank { BiometricLock.FAILED_MESSAGE }
            },
        )
    }

    override fun onDestroy() {
        // 1.0.120 — 창 밝기 override 가 남지 않게 원복하고 Activity 참조를 지운다
        runCatching { if (taskDimSavedBrightness != null) setTaskDim(false) }
        if (current?.get() === this) current = null
        cancelRestartListen()
        cancelGate()
        gateScope.cancel()
        speech.destroy()
        super.onDestroy()
    }

    /** 1.0.120 — 작업 중 최저 밝기 원복용 원래 창 밝기 (BRIGHTNESS_OVERRIDE_NONE = -1f 포함) */
    private var taskDimSavedBrightness: Float? = null

    /** 1.0.120 — 화면 조작 작업 중 화면 꺼짐 방지: 창에 FLAG_KEEP_SCREEN_ON 을 걸거나 해제한다 (어느 스레드에서 불러도 UI 스레드로) */
    fun setKeepScreenOn(on: Boolean) {
        runOnUiThread {
            runCatching {
                if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    /**
     * 1.0.120 — 작업 중 최저 밝기: 창 밝기를 [TaskScreenGuard.DIM_BRIGHTNESS](0.01f)로 낮추고,
     * 해제 시 원래 값(없었으면 BRIGHTNESS_OVERRIDE_NONE)으로 100% 원복한다.
     */
    fun setTaskDim(on: Boolean) {
        runOnUiThread {
            runCatching {
                val attrs = window.attributes
                if (on) {
                    if (taskDimSavedBrightness == null) taskDimSavedBrightness = attrs.screenBrightness
                    attrs.screenBrightness = com.nexus.agent.agent.TaskScreenGuard.DIM_BRIGHTNESS
                } else {
                    attrs.screenBrightness = taskDimSavedBrightness ?: android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    taskDimSavedBrightness = null
                }
                window.attributes = attrs
            }
        }
    }

    /** 1.0.120 — 사용자가 화면을 직접 만지면 진행 중인 OLED '더 어둡게' 막을 즉시 걷는다 */
    override fun onUserInteraction() {
        super.onUserInteraction()
        runCatching { com.nexus.agent.agent.NexusAccessibilityService.instance?.hideDimOverlay() }
    }

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun cancelRestartListen() {
        mainHandler.removeCallbacks(restartListenRunnable)
    }

    /** 1.0.65 — 듣기 전 화자 확인 게이트를 취소한다 */
    private fun cancelGate() {
        gateJob?.cancel()
        gateJob = null
    }

    /** 1.0.28 — 자동 재시작 공통 조건: 통화 중 · 음소거 아님 · 연속 대화 · 발화 중 아님 · 에이전트 실행 중 아님 */
    private fun canAutoRestart(): Boolean =
        callActive.value && !callMuted.value && app.settings.continuousVoice &&
            !app.speaker.speaking.value && !app.agent.state.value.running

    private fun scheduleRestartListen(delayMs: Long) {
        mainHandler.removeCallbacks(restartListenRunnable)
        mainHandler.postDelayed(restartListenRunnable, delayMs)
    }

    private fun restartListeningIfAllowed() {
        if (!canAutoRestart()) return
        if (listening.value || speech.isListeningOrStarting) return
        startListening()
    }

    fun startListening() {
        // 1.0.28 — 예약된 자동 재시작이 겹치지 않도록 항상 먼저 취소한다
        cancelRestartListen()
        cancelGate()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListen = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        // 1.0.28 — 이미 시작 중이거나 듣는 중이면 중복으로 마이크를 켜지 않는다
        if (speech.isListeningOrStarting) return
        app.speaker.stop()
        partial.value = ""
        app.router.prewarm()
        // 1.0.74 — 상시 감시 루프의 AudioRecord 가 마이크를 쥐고 있지 않게 즉시 양보시킨다
        //          (listeningActive 선반영 + 서비스 녹음기 즉시 해제 → 200ms 폴링을 기다리지 않는다)
        listeningActive = true
        AlwaysOnVoiceService.yieldMicForListen()
        // 1.0.74 — 능동 통화(통화 버튼 · 통화 중 재청취)에서는 화자 확인 게이트(AudioRecord)를 다시 열지 않고
        //          곧바로 SpeechRecognizer 를 켠다. 평소 대기에서는 기존 내 목소리 필터를 그대로 유지한다.
        if (!VoiceSpeakerGate.shouldGateBeforeListen(app.settings.voiceOnlyFilterEnabled, app.voiceProfile.hasProfile(), callActive.value || canAutoRestart())) {
            listening.value = true
            speech.start()
            return
        }
        // 1.0.65 — "내 목소리만 통화·음성메시지에 들어가게": 등록된 내 목소리 프로필이 있고 설정이 켜져 있으면
        //            SpeechRecognizer 를 열기 전에 짧은 화자 확인 게이트를 먼저 통과한다
        if (!VoiceSpeakerGate.shouldFilter(app.settings.voiceOnlyFilterEnabled, app.voiceProfile.hasProfile())) {
            listening.value = true
            speech.start()
            return
        }
        listening.value = true
        gateJob = gateScope.launch {
            val result = runCatching { speakerGate.awaitMyVoice() }.getOrDefault(VoiceSpeakerGate.Result.SILENT)
            gateJob = null
            if (result == VoiceSpeakerGate.Result.PASS) {
                if (callActive.value && callMuted.value) {
                    listening.value = false
                    listeningActive = false
                    return@launch
                }
                if (!speech.isListeningOrStarting) speech.start()
            } else {
                // 내 목소리가 잡히지 않았거나 타인 목소리만 들렸다 → AI 에 보내지 않고 듣기를 접는다(통화 중이면 다시 기다린다)
                listening.value = false
                listeningActive = false
                partial.value = ""
                if (canAutoRestart()) scheduleRestartListen(VoiceSpeakerGate.BLOCK_PAUSE_MS)
            }
        }
    }

    fun stopListening() {
        cancelRestartListen()
        cancelGate()
        speech.stop()
    }

    /** 1.0.80 — AI 가 말하는 동안 마이크를 계속 열어 두고 사용자 발화(Barge-in)를 감지한다 */
    private fun startBargeInMonitor() {
        if (!callActive.value || callMuted.value) return
        if (bargeInMonitor?.isRunning == true) return
        // 1.0.112 — 말이 시작됐는데 인식기가 아직 마이크를 쥐고 있으면 먼저 놓게 해서 끼어들기 감지기가 마이크를 잡게 한다
        if (speech.isListeningOrStarting || listening.value) {
            runCatching { speech.cancel() }
            listening.value = false
            listeningActive = false
            partial.value = ""
        }
        val m = bargeInMonitor ?: com.nexus.agent.voice.BargeInMonitor(this, app.voiceProfile).also { bargeInMonitor = it }
        m.start(gateScope) {
            // 말 중간 끊기: AI 발화 즉시 정지 + 대본 타이핑 멈춤 → 지연·재시도 없이 바로 사용자 말을 듣는다
            runCatching { app.speaker.stop() }
            cancelRestartListen()
            callNotice.value = ""
            mainHandler.post {
                if (callActive.value && !callMuted.value && !speech.isListeningOrStarting) startListening()
            }
        }
    }

    /**
     * 1.0.112 — 말하는 중 음성 화면(대본·말풍선·버튼)을 한 번 탭하면 즉시 발화를 멈추고 듣기로 전환한다 (지연 0ms).
     */
    fun interruptSpeakingAndListen() {
        runCatching { app.speaker.stop() }
        cancelRestartListen()
        cancelGate()
        callNotice.value = ""
        if (callActive.value && !callMuted.value) {
            mainHandler.post {
                if (callActive.value && !callMuted.value && !speech.isListeningOrStarting) startListening()
            }
        }
    }

    private fun stopBargeInMonitor() {
        bargeInMonitor?.stop()
        bargeInMonitor = null
    }

    /** 1.0.22 — 라이브 음성 통화 열기: 전체 화면 전화 UI + 바로 듣기 시작 */
    fun startVoiceCall() {
        cancelRestartListen()
        cancelGate()
        speech.cancel()
        callActive.value = true
        callMuted.value = false
        callNotice.value = ""
        callCameraOn.value = false
        callFrameJpegB64 = null
        app.voiceCallActive = true
        // 1.0.88 — 통화 시작 시 클라우드 TTS 호스트 DNS/TCP/TLS 워밍업으로 첫 소리 지연을 줄인다
        runCatching { app.speaker.warmupCloudTts() }
        startListening()
    }

    /** 통화 종료: 마이크·음성 출력·카메라 프레임 모두 정리 */
    fun endVoiceCall() {
        cancelRestartListen()
        cancelGate()
        stopBargeInMonitor()
        callActive.value = false
        callMuted.value = false
        callCameraOn.value = false
        callFrameJpegB64 = null
        app.voiceCallActive = false
        callNotice.value = ""
        runCatching { speech.cancel() }
        app.speaker.stop()
    }

    /** 음소거 토글: 끄면 마이크를 멈추고, 켜면 다시 듣기 시작 */
    fun toggleCallMute() {
        callMuted.value = !callMuted.value
        cancelRestartListen()
        cancelGate()
        if (callMuted.value) stopBargeInMonitor()
        if (callMuted.value) {
            speech.cancel()
            listening.value = false
            listeningActive = false
            partial.value = ""
        } else {
            callNotice.value = ""
            startListening()
        }
    }

    companion object {
        /** 1.0.28 — 자동 재시작 지연: 치명적 바인딩 오류는 바인딩이 풀릴 시간을 두고 여유 있게 */
        const val RETRY_DELAY_FATAL_MS = 750L
        const val RETRY_DELAY_SILENCE_MS = 300L
        const val RETRY_DELAY_ERROR_MS = 600L

        /** 1.0.41 — 앱이 화면에 있는지 · 마이크로 듣는 중인지 (상시 대기 서비스가 자기 목소리에 반응하지 않게) */
        @Volatile var resumed: Boolean = false
        @Volatile var listeningActive: Boolean = false
        /** 1.0.56 — 마지막으로 ACTION_WAKE 를 받은 시각 (화면 밖 폴백 판단용) */
        @Volatile var lastWakeHandledAt: Long = 0L
        /**
         * 1.0.120 — 지금 살아 있는 MainActivity 약한 참조.
         * 화면 조작 작업 중 화면 꺼짐 방지(FLAG_KEEP_SCREEN_ON)와 최저 밝기(screenBrightness)를 창에 걸고 finally 에서 원복하는 데 쓴다.
         */
        @Volatile var current: java.lang.ref.WeakReference<MainActivity>? = null
    }
}

/** 1.0.38 — 이 폭 이상(태블릿·가로 화면)에서는 사이드바가 콘텐츠를 밀어내는 푸시 분할로 열린다 */
const val PUSH_SIDEBAR_MIN_WIDTH_DP = 600

/**
 * 1.0.48 — 사이드바 하이라이트(activeId)는 현재 보고 있는 화면의 대화방과 항상 일치해야 한다.
 *  - IMAGE → imageChat 이 열고 있는 방 id
 *  - VIDEO → videoChat 이 열고 있는 방 id
 *  - AUTOMATION → team 이 열고 있는 세션의 저장 대화방(chatId, 아직 동기화 전이면 null)
 *  - HOME → AgentEngine 의 activeSessionId
 *  - 그 외 화면(설정·보관함 등)은 홈 채팅의 activeSessionId 를 유지한다
 */
internal fun sidebarActiveId(
    screen: Screen,
    agentActiveId: Long?,
    imageActiveId: Long?,
    videoActiveId: Long?,
    teamChatId: Long?,
): Long? = when (screen) {
    Screen.IMAGE -> imageActiveId
    Screen.VIDEO -> videoActiveId
    Screen.AUTOMATION -> teamChatId?.takeIf { it > 0L }
    Screen.HOME -> agentActiveId
    else -> agentActiveId
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun NexusRoot(activity: MainActivity) {
    val app = activity.app
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    val configuration = LocalConfiguration.current
    // 1.0.38 — 넓은 화면(태블릿)은 사이드바 기본 열림, 좁은 폰 세로 화면은 기본 닫힘
    var sidebarOpen by rememberSaveable { mutableStateOf(configuration.screenWidthDp >= PUSH_SIDEBAR_MIN_WIDTH_DP) }
    val sessions by app.sessionStore.sessions.collectAsState()
    // 1.0.111 — 첫 메시지를 보내기 전 빈 "새 대화" 세션은 사이드바에 나타나지 않는다
    val sidebarSessions = remember(sessions) { com.nexus.agent.data.visibleSidebarSessions(sessions) }
    val account by app.sync.account.collectAsState()
    // 1.0.66 — 게스트(로그아웃) 상태에서는 사이드바에도 기본 채팅 + 로그인/회원가입만 보여 준다
    val loggedIn = account != null
    // 1.0.48 — 사이드바 하이라이트(activeId)는 현재 보고 있는 화면의 대화방(동영상·이미지·자동화·홈)과 항상 일치시킨다
    val agentActiveId by app.agent.activeSessionId.collectAsState()
    // 1.0.97 — 답장 알림을 누르면 그 방을 열고, 화면·대화방을 NexusApp 에 기록해 알림 중복을 막는다
    val pendingReplySession by activity.pendingReplySession
    LaunchedEffect(pendingReplySession) {
        val sid = pendingReplySession ?: return@LaunchedEffect
        val opened = app.agent.syncActiveSessionId(sid)
        if (opened) screen = Screen.HOME
        com.nexus.agent.agent.ReplyNotifier.cancel(activity, sid)
        activity.pendingReplySession.value = null
    }
    LaunchedEffect(screen, agentActiveId) {
        val activeSid = agentActiveId
        NexusApp.activeScreenName = screen.name
        NexusApp.viewingHomeSessionId = if (screen == Screen.HOME) (activeSid ?: -1L) else -1L
        if (screen == Screen.HOME && activeSid != null && activeSid > 0L) {
            com.nexus.agent.agent.ReplyNotifier.cancel(activity, activeSid)
        }
    }
    val imageActiveId by app.imageChat.activeSessionId.collectAsState()
    val videoActiveId by app.videoChat.activeSessionId.collectAsState()
    val teamUi by app.team.state.collectAsState()
    val activeId = sidebarActiveId(screen, agentActiveId, imageActiveId, videoActiveId, teamUi.session?.chatId)
    val state by app.agent.state.collectAsState()
    val chat by app.agent.chat.collectAsState()
    val settingsVer by app.settings.version.collectAsState()
    val agentName = remember(settingsVer) { app.settings.agentNameOr() }
    // 1.0.39 — 라이트 모드에서는 상태·내비게이션 바 아이콘을 어둡게(밝은 배경에 맞게) 바꾼다
    val darkTheme = NexusColors.isDark
    LaunchedEffect(darkTheme) {
        val light = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        activity.enableEdgeToEdge(
            statusBarStyle = if (darkTheme) dark else light,
            navigationBarStyle = if (darkTheme) dark else light,
        )
    }
    // 1.0.38 — 새 창·뒤로가기 스택 없이 콘텐츠만 즉시 바꾼다
    val go: (Screen) -> Unit = { target -> if (target != screen) screen = target }
    // 1.0.119 [B-1] — 접근성(Accessibility) 자동 조작: testTag 를 리소스 ID 로 노출한다 (UiAutomator/Maestro 에서 감지)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(NexusColors.Bg)
            .testTag("nox_root")
            .semantics {
                testTagsAsResourceId = true
                contentDescription = "NOX 앱 루트 화면"
            },
    ) {
        // 1.0.103 — 홈 외 화면도 같은 Liquid Glass 앰비언트 백드롭 위에 그린다 (홈은 HomeScreen 이 직접 그림)
        // 1.0.115 — 설정 박스·카드·버튼도 은은한 광학 굴절을 받도록, 홈 외 화면은 앰비언트 백드롭을 백드롭 소스로 기록하고
        //           LocalBackdropBlurState 를 제공한다 (liquidGlass SURFACE 가 자동으로 glassBackdropBlur 를 건다)
        val pageBackdrop = rememberBackdropBlurState()
        if (screen != Screen.HOME) AmbientBackdrop(
            busy = state.running || state.chatting,
            modifier = Modifier.fillMaxSize().backdropSource(pageBackdrop),
        )
        val wide = maxWidth >= PUSH_SIDEBAR_MIN_WIDTH_DP.dp
        val sidebarWidth = minOf(312.dp, maxWidth * 0.84f)
        // 화면 폭이 바뀌면(회전·분할) 넓은 화면은 열림, 좁은 화면은 닫힘으로 맞춘다
        LaunchedEffect(wide) { sidebarOpen = wide }
        // 시스템 뒤로가기: 2차 상세 → 부모(설정), 1차(비-HOME) → HOME, 좁은 화면 사이드바 열림 → 닫기
        BackHandler(enabled = screen.depth >= 2 || screen != Screen.HOME || (wide.not() && sidebarOpen)) {
            when {
                screen.depth >= 2 -> screen = screen.parent
                screen != Screen.HOME -> screen = Screen.HOME
                else -> sidebarOpen = false
            }
        }
        // 1.0.41 — 잠금 중에는 맨 나중에 등록한 이 핸들러가 뒤로가기를 가로채 빠져나가지 못하게 한다
        BackHandler(enabled = activity.locked.value) { /* 잠금 중에는 뒤로가기로 빠져나가지 않는다 */ }
        val closeIfNarrow: () -> Unit = { if (!wide) sidebarOpen = false }
        val sidebar: @Composable () -> Unit = {
            ChatSidebar(
                sessions = sidebarSessions,
                activeId = activeId,
                agentName = agentName,
                running = state.running,
                loggedIn = loggedIn,
                onClose = { sidebarOpen = false },
                onNew = {
                    closeIfNarrow()
                    // 1.0.46 — 작업·생성이 진행 중이어도 `새 대화` 는 항상 눌린다 (AgentEngine 이 이전 작업을 안전하게 취소)
                    if (state.running || chat.any { it.role == Role.USER }) app.agent.newSession()
                    screen = Screen.HOME
                },
                onSearch = { closeIfNarrow(); go(Screen.SEARCH) },
                onSelect = { session ->
                    closeIfNarrow()
                    // 1.0.48 — 전환이 성공한 경우에만 화면을 바꾼다(선택한 방·화면·하이라이트가 항상 같은 방을 가리킨다)
                    if (openSessionFromList(app, session, go)) {
                        // 일반·코딩·학습 등 홈 채팅 세션은 어느 화면에서 눌러도 바로 홈 채팅으로 전환해 보여 준다
                        if (session.mode != ChatSession.MODE_IMAGE && session.mode != ChatSession.MODE_VIDEO && session.mode != ChatSession.MODE_TEAM) {
                            screen = Screen.HOME
                        }
                    }
                },
                onDelete = { id -> app.agent.deleteSession(id) },
                onOpen = { target ->
                    closeIfNarrow()
                    if (target == Screen.CODE) {
                        // `</> 코딩` — 편집기 화면 대신 코딩 능력이 켜진 새 일반 채팅을 연다 (1.0.24)
                        // 1.0.119 [P1-7] — 이전 방의 글쓰기·학습·검색 등 다른 능력이 합쳐져 남지 않게 먼저 모두 끈다
                        app.settings.clearAbilities()
                        app.settings.codingMode = true
                        // 1.0.46 — 진행 중이어도 코딩 새 대화를 바로 연다
                        if (state.running || chat.any { it.role == Role.USER }) app.agent.newSession()
                        screen = Screen.HOME
                    } else go(target)
                },
                onCall = {
                    closeIfNarrow()
                    screen = Screen.HOME
                    activity.startVoiceCall()
                },
                activeScreen = screen,
                modifier = Modifier.width(sidebarWidth).fillMaxHeight(),
            )
        }
        val reduceMotionForNavigation = rememberReduceMotion()
        // 1.0.111 — Apple 감쇠 리듬: 28dp 부드러운 슬라이드 + 미세 스케일(0.97↔1.0) + AppleEase 400ms 전환
        val navSlidePx = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.roundToPx() }
        val content: @Composable () -> Unit = {
            // 1.0.111 — 삼성처럼 휙휙 바뀌지 않고, Apple iOS처럼 자연스러운 딜레이(400ms)와 감쇠 커브로 전환한다.
            // 방향(깊이 들어가면 오른쪽 →, 나오면 왼쪽 ←)에 맞춰 28dp 슬라이드 + 0.97↔1.0 미세 스케일,
            // 뒤로 물러나는 화면은 살짝 어두워지며 2dp 블러로 깊이감을 준다. Reduce Motion 이면 페이드만 쓴다.
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    if (reduceMotionForNavigation) {
                        fadeIn(tween(100, easing = NexusMotion.AppleEase)) togetherWith fadeOut(tween(80))
                    } else {
                        val forward = targetState.depth >= initialState.depth
                        val dir = if (forward) 1f else -1f
                        (fadeIn(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase)) +
                            slideInHorizontally(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase)) { (navSlidePx * dir).toInt() } +
                            scaleIn(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase), initialScale = 0.97f)) togetherWith
                            (fadeOut(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase)) +
                                slideOutHorizontally(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase)) { (-navSlidePx * 0.72f * dir).toInt() } +
                                scaleOut(tween(NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase), targetScale = 0.985f))
                    }
                },
                label = "screen",
            ) { s ->
                // The departing page gets a very short, low-radius softening pass.
                // This is a Gaussian transition blur (not a fake claim of directional optical motion blur).
                val transitionBlur by transition.animateFloat(
                    transitionSpec = { tween(if (reduceMotionForNavigation) 0 else NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase) },
                    label = "screenTransitionBlur",
                ) { state -> if (state == EnterExitState.PostExit && !reduceMotionForNavigation) 2.0f else 0f }
                // 1.0.111 — 뒤로 물러나는 화면은 살짝 어두워지며 2dp 블러로 깊이감 (iOS 전환 느낌)
                val dim by transition.animateFloat(
                    transitionSpec = { tween(if (reduceMotionForNavigation) 0 else NexusMotion.NAV_DURATION_MS, easing = NexusMotion.AppleEase) },
                    label = "screenTransitionDim",
                ) { state -> if (state == EnterExitState.PostExit && !reduceMotionForNavigation) 0.10f else 0f }
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && transitionBlur > 0.05f) {
                            val radius = transitionBlur.dp.toPx()
                            BlurEffect(radius, radius, TileMode.Clamp)
                        } else null
                    }
                ) {
                if (dim > 0.01f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = dim }.background(Color.Black))
                if (s == Screen.HOME) {
                    HomeScreen(activity, go, onMenu = { sidebarOpen = !sidebarOpen })
                } else {
                    // 1.0.115 — 모든 설정 화면의 카드·박스·버튼에 광학 굴절을 입히도록 백드롭 상태를 내려 준다
                    CompositionLocalProvider(LocalBackdropBlurState provides pageBackdrop) {
                        when {
                            // 1.0.43 — 자동화도 일반 채팅(HomeScreen)과 같은 메뉴 · 자동화 팀 드롭다운 · ＋ 헤더를 직접 그린다
                            s == Screen.AUTOMATION -> AutomationScreen(activity, go, onMenu = { sidebarOpen = !sidebarOpen })
                            s.depth >= 2 -> SubPage(s, s.parent, onBack = { go(s.parent) }) { ScreenBody(activity, s, go) }
                            else -> TopLevelPage(s, onMenu = { sidebarOpen = !sidebarOpen }) { ScreenBody(activity, s, go) }
                        }
                    }
                }
                }
            }
        }
        if (wide) {
            // 1.0.38 — 태블릿·넓은 화면: 푸시(분할) 사이드바
            // 사이드바를 열면 오른쪽 콘텐츠 폭이 자연스럽게 줄고, 닫으면 콘텐츠가 전체 폭으로 넓어진다 (플로팅으로 덮지 않는다)
            Row(Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = sidebarOpen,
                    enter = expandHorizontally(NexusMotion.appleSpring()) + fadeIn(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)),
                    exit = shrinkHorizontally(NexusMotion.appleSpring()) + fadeOut(tween(220, easing = NexusMotion.AppleEase)),
                ) { sidebar() }
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            }
        } else {
            // 1.0.52 — 좁은 화면도 덮지 않는다: 사이드바가 들어온 만큼 콘텐츠를 오른쪽으로 민다
            // 1.0.106 — 사이드바가 열리면 메인 채팅 화면이 부드럽게 scale 0.94f 축소 + 우측 이동 + 8dp 블러(API 31+) 로 물러나
            //          iOS 공간 깊이감이 바로 체감된다 (Reduce Motion 이면 이동만 · 블러/축소 생략)
            val open by animateFloatAsState(
                if (sidebarOpen) 1f else 0f,
                NexusMotion.appleSpring(), label = "push",
            )
            val depthOpen = open.coerceIn(0f, 1f)
            val depthScale = if (reduceMotionForNavigation) 1f else sidebarDepthScale(depthOpen)
            val depthBlurDp = if (reduceMotionForNavigation) 0f else sidebarDepthBlurDp(depthOpen)
            Box(Modifier.fillMaxSize().clipToBounds()) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    translationX = sidebarWidth.toPx() * depthOpen + 26.dp.toPx() * depthOpen
                    scaleX = depthScale
                    scaleY = depthScale
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && depthBlurDp > 0.05f) {
                        val radius = depthBlurDp.dp.toPx()
                        renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                    } else {
                        renderEffect = null
                    }
                }) {
                    content()
                    // 밀려난 콘텐츠를 누르면 사이드바만 닫힌다
                    if (sidebarOpen) {
                        Box(
                            Modifier.fillMaxSize().clickable(
                                interactionSource = remember { MutableInteractionSource() }, indication = null,
                            ) { sidebarOpen = false }
                        )
                    }
                }
                if (sidebarOpen || open > 0.01f) {
                    Box(Modifier.fillMaxHeight().graphicsLayer { translationX = -sidebarWidth.toPx() * (1f - depthOpen) }) { sidebar() }
                }
            }
        }
        // 1.0.73 — 전체 화면 라이브 통화(카메라 포함)는 사이드바까지 덮는 루트 최상단에 그린다.
        //          콘텐츠 영역(HomeScreen) 안에 그리면 태블릿 가로 화면에서 왼쪽 사이드바가 옆에 남아 빈공간처럼 보였고,
        //          카메라 프리뷰도 전체 화면을 꽉 채우지 못했다.
        val callUiActive by activity.callActive
        AnimatedVisibility(
            visible = callUiActive,
            enter = fadeIn(tween(180, easing = NexusMotion.EaseOut)) + slideInVertically(NexusMotion.easeOut(260)) { it / 8 },
            exit = fadeOut(tween(140, easing = NexusMotion.EaseOut)) + slideOutVertically(NexusMotion.easeOut(200)) { it / 8 },
        ) {
            LiveCallScreen(activity, onClose = { activity.endVoiceCall() })
        }
        // 1.0.111 — 모든 삭제 버튼이 띄우는 iOS 스타일 확인 팝업 (취소 + 빨간 삭제)
        DeleteConfirmHost()
        // 1.0.34 — 클로드 스타일 전체화면 아티팩트 뷰어 (어느 화면 위에도 바로 덮는다 — 화면 이동 없음)
        ArtifactSheet.request?.let { req ->
            ArtifactViewerOverlay(req) { ArtifactSheet.close() }
        }
        // 1.0.36 — 뷰어의 [AI로 수정] 으로 코딩 모드가 시작되면 홈 채팅으로 이동해 진행 상황을 보여 준다
        LaunchedEffect(ArtifactSheet.goHomeSignal) {
            if (ArtifactSheet.goHomeSignal > 0) screen = Screen.HOME
        }
        // 1.0.41 — 얼굴인식·생체인증 잠금: 잠긴 동안 어떤 화면·뷰어 위에도 잠금 오버레이를 덮는다
        // 1.0.63 — 자체 학습 얼굴 잠금이면 OS 생체인증 대신 카메라 얼굴인식 잠금 화면을 덮는다
        val locked by activity.locked
        if (locked) {
            if (activity.customFaceLock.value) {
                CustomFaceLockOverlay(
                    activity = activity,
                    agentName = agentName,
                    notice = activity.lockNotice.value,
                    onUnlocked = { activity.onCustomFaceUnlocked() },
                )
            } else {
                AppLockOverlay(
                    agentName = agentName,
                    notice = activity.lockNotice.value,
                    onUnlock = { activity.requestUnlock() },
                )
            }
        }
    }
}

/** 1.0.38 — 1차(톱레벨) 화면 본문 분기 */
@Composable
private fun ScreenBody(activity: MainActivity, s: Screen, go: (Screen) -> Unit) {
    when (s) {
        Screen.SETTINGS -> SettingsHub(activity, go)
        // 1.0.65 — 로그아웃 상태에서는 기본 채팅만: 계정 귀속 기능은 로그인 안내로 잠근다
        Screen.MODELS -> LoginRequiredScreen(activity, AccountAccess.API_KEYS, go) { ModelsScreen(activity) }
        Screen.DEVICE -> DeviceScreen(activity)
        Screen.PREFS -> LoginRequiredScreen(activity, AccountAccess.VOICE, go) { SettingsScreen(activity, go) }
        // 1.0.63 — 자체 얼굴 학습·인식 전용 화면
        Screen.FACE_ENROLL -> LoginRequiredScreen(activity, AccountAccess.FACE, go) { FaceEnrollScreen(activity, go) }
        // 1.0.67 — 내 목소리 학습·실시간 테스트 전용 화면
        Screen.VOICE_ENROLL -> LoginRequiredScreen(activity, AccountAccess.VOICE, go) { VoiceEnrollScreen(activity, go) }
        Screen.MEMORY -> LoginRequiredScreen(activity, AccountAccess.MEMORY, go) { MemoryScreen(activity) }
        Screen.HISTORY -> HistoryScreen(activity, go)
        Screen.TASKS -> TasksScreen(activity)
        Screen.DIAGNOSTICS -> DiagnosticLogScreen(activity, go)
        Screen.CLOUD -> CloudScreen(activity)
        Screen.CODE -> StudioScreen(activity, s, go)
        Screen.ARTIFACTS -> StudioScreen(activity, s, go)
        Screen.SEARCH -> SearchScreen(activity, go)
        Screen.PROJECTS -> ProjectsScreen(activity, go)
        Screen.LIBRARY -> LibraryScreen(activity, go)
        Screen.VIDEO -> VideoScreen(activity, go)
        Screen.IMAGE -> ImageScreen(activity, go)
        Screen.AGENT -> AgentScreen(activity, go)
        Screen.SCHEDULES -> SchedulesScreen(activity, go)
        Screen.PLUGINS -> LoginRequiredScreen(activity, AccountAccess.PLUGINS, go) { PluginsScreen(activity, go) }
        Screen.AUTOMATION -> AutomationScreen(activity, go)
        Screen.SKILLS -> SkillCatalogScreen(activity, go)
        Screen.HOME -> {}
    }
}

/**
 * 1.0.38 — 1차(톱레벨) 화면 틀.
 * `< 뒤로가기` 대신 사이드바 토글(``)만 두고, 콘텐츠는 [NexusRoot] 오른쪽 메인 영역에 그대로 전환된다.
 */
@Composable
private fun TopLevelPage(screen: Screen, onMenu: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleButton(Glyph.MENU, onMenu, size = 36.dp, bg = Color.Transparent, fg = NexusColors.Text, iconSize = 18.dp)
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 880.dp).fillMaxSize().padding(horizontal = 20.dp)) { content() }
        }
    }
}

/** 2차 상세 화면 틀: 왼쪽 위 `< 설정` 뒤로 가기 + 가운데 정렬된 본문 */
@Composable
fun SubPage(screen: Screen, parent: Screen, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 14.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = onBack).padding(end = 10.dp, top = 1.dp, bottom = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(NexusColors.Panel2)
                        .border(0.6.dp, NexusColors.Hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.BACK, NexusColors.Text, size = 16.dp) }
                Spacer(Modifier.width(9.dp))
                Text(
                    if (parent == Screen.HOME) "홈" else parent.title,
                    color = NexusColors.Text.copy(alpha = 0.85f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp,
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 880.dp).fillMaxSize().padding(horizontal = 20.dp)) { content() }
        }
    }
}
