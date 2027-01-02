package com.nexus.agent.sync

import android.app.Activity
import android.content.Context
import android.os.Build
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.OAuthCredential
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.Role
import com.nexus.agent.data.AuthCodeUtil
import com.nexus.agent.data.CloudCrypto
import com.nexus.agent.data.CloudDocBudget
import com.nexus.agent.data.CloudExtras
import com.nexus.agent.data.CloudSettingsGuard
import com.nexus.agent.data.DeviceInfo
import com.nexus.agent.data.EmailAuthPolicy
import com.nexus.agent.data.ExtrasSync
import com.nexus.agent.data.GuestIsolation
import com.nexus.agent.data.MemoryScope
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.RemoteCommandInfo
import com.nexus.agent.data.RemoteRoute
import com.nexus.agent.data.RemoteRouter
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SettingsSync
import com.nexus.agent.data.SyncSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** 로그인한 구글 계정 정보 */
data class AccountInfo(val uid: String, val email: String = "", val displayName: String = "")

/** 메일 인증 코드 화면 상태 */
data class AuthCodeUi(
    val busy: Boolean = false,
    val sentTo: String? = null,
    val expiresAt: Long = 0L,
    val message: String = "",
    val messageOk: Boolean = false,
)

/**
 * Google 로그인(Firebase Auth) · 설정/모델/API 키 실시간 동기화(Firestore) ·
 * 기기 등록·메일 6자리 코드 인증 · 기기 간 원격 명령(nexus_commands)을 담당한다.
 *
 * Firestore 최상위 컬렉션(기존 웹 앱과 충돌 없음):
 *   nexus_settings/{uid}                 설정 JSON + API 키 map + updatedAt + updatedByDevice
 *   nexus_devices/{uid}_{deviceId}       기기 이름·온라인·마지막 접속·원격 신뢰 여부
 *   nexus_auth_codes/{uid}_{deviceId}    무작위 6자리 코드의 SHA-256 해시 + 만료(10분)
 *   nexus_commands/{autoId}              보낸 원격 명령(pending → running → done/error/timeout)
 */
class FirebaseSync(private val app: NexusApp) {

    private val prefs = app.getSharedPreferences("nexus_cloud", Context.MODE_PRIVATE)
    private val ui = app.appScope

    val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }
    val db: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }

    private val _account = MutableStateFlow<AccountInfo?>(null)
    val account: StateFlow<AccountInfo?> = _account

    private val _syncStatus = MutableStateFlow("")
    val syncStatus: StateFlow<String> = _syncStatus

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing

    /** 1.0.66 — 클라우드에 실제로 저장·복원된 항목 수 요약 (CloudScreen "클라우드 저장 확인") */
    private val _syncSummary = MutableStateFlow(SyncSummary())
    val syncSummary: StateFlow<SyncSummary> = _syncSummary

    private val _lastSyncAt = MutableStateFlow(prefs.getLong("last_sync_at", 0L))
    val lastSyncAt: StateFlow<Long> = _lastSyncAt

    private val _devices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val devices: StateFlow<List<DeviceInfo>> = _devices

    private val _remoteTrusted = MutableStateFlow(app.settings.remoteTrusted)
    val remoteTrusted: StateFlow<Boolean> = _remoteTrusted

    private val _authCodeUi = MutableStateFlow(AuthCodeUi())
    val authCodeUi: StateFlow<AuthCodeUi> = _authCodeUi

    private val _activeCommand = MutableStateFlow<RemoteCommandInfo?>(null)
    val activeCommand: StateFlow<RemoteCommandInfo?> = _activeCommand

    private val _incoming = MutableStateFlow<RemoteCommandInfo?>(null)
    val incoming: StateFlow<RemoteCommandInfo?> = _incoming

    /** 이 기기의 영구 ID (앱을 지우기 전까지 유지) */
    val deviceId: String = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("device_id", it).apply()
    }

    @Volatile private var applyingRemote = false
    private var uploadJob: Job? = null
    /** 1.0.77 — 아직 올리지 못한 로컬 설정·API 키 변경이 있는지 (백그라운드 진입 시 즉시 flush 판단) */
    @Volatile private var pendingUpload = false
    /** 1.0.77 — 업로드 세대 번호 (업로드 중 새 변경이 들어오면 pendingUpload 를 지우지 않기 위함) */
    @Volatile private var uploadGeneration = 0L
    private var heartbeatJob: Job? = null
    private var settingsListener: ListenerRegistration? = null
    private var devicesListener: ListenerRegistration? = null
    private var commandListener: ListenerRegistration? = null
    private val handledCommands = ConcurrentHashMap.newKeySet<String>()
    private val commandMutex = Mutex()
    private var started = false
    @Volatile private var lastGmailError = ""
    /** 1.0.66 — 로그인/가입 직후 Firebase Auth 리스너의 중복 onSignedIn 을 막는다 (게스트 정리 후 직접 처리) */
    @Volatile private var suppressAuthListener = false
    /** 1.0.66 — 로그인 직후 첫 클라우드 동기화 Job (signIn/signUp 이 완료를 기다려 요약을 즉시 갱신한다) */
    private var initialSyncJob: Job? = null
    /** 1.0.112 — 다른 기기가 마지막으로 쓴 클라우드 문서 시각 (시계 오차와 무관하게 새 문서인지 판별) */
    @Volatile private var lastCloudDocAt: Long = 0L
    /** 1.0.112 — 채팅 화면 복귀 시 증분 pull 중복 방지 */
    private val pullInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    // ─────────────────────────── 시작 ───────────────────────────

    /** NexusApp.onCreate 에서 한 번 호출. 이미 로그인된 계정이 있으면 이어서 동기화를 시작한다. */
    fun start() {
        if (started) return
        started = true
        runCatching {
            auth.addAuthStateListener { fa ->
                val u = fa.currentUser
                if (u == null) {
                    val wasSignedIn = _account.value != null
                    // 1.0.77 — 세션 만료(Auth 초기화 지연 포함)로 계정이 없어지면 연결만 끊는다(clearUserState).
                    //          로컬 설정·API 키·금고·기억·얼굴·목소리 프로필은 절대 지우지 않는다.
                    if (wasSignedIn) clearUserState()
                } else {
                    if (suppressAuthListener) return@addAuthStateListener
                    val acc = AccountInfo(u.uid, u.email.orEmpty(), u.displayName.orEmpty())
                    if (_account.value?.uid != acc.uid) onSignedIn(acc)
                }
            }
        }.onFailure {
            _syncStatus.value = "Firebase 초기화 실패: ${it.message?.take(120)}"
        }
        // 1.0.77 — 앱 시작 시 자동 정리(ensureGuestIsolated → purgeLocalAccountData)를 완전히 제거했다.
        //          미로그인·세션 만료 상태로 시작해도 로컬 설정·API 키는 그대로 보존된다.
    }

    /** 접근성 서비스가 켜질 때도 리스너가 살아 있는지 확인한다 (백그라운드 수신) */
    fun ensureStarted() {
        if (!started) start()
        val acc = _account.value ?: return
        if (commandListener == null) startCommandListener(acc.uid)
    }

    private fun onSignedIn(acc: AccountInfo) {
        if (_account.value?.uid == acc.uid) return
        _account.value = acc
        // 1.0.66 — 이 기기에 계정 데이터가 있다는 표시 (게스트로 돌아올 때 잔여 데이터 판별)
        prefs.edit().putString(GuestIsolation.KEY_LAST_ACCOUNT_UID, acc.uid).apply()
        _authCodeUi.value = AuthCodeUi()
        _remoteTrusted.value = app.settings.remoteTrusted
        initialSyncJob?.cancel()
        initialSyncJob = ui.launch {
            runCatching { registerDevice() }.onFailure { _syncStatus.value = "기기 등록 실패: ${it.message?.take(120)}" }
            startDevicesListener(acc.uid)
            startSettingsListener(acc.uid)
            startCommandListener(acc.uid)
            startHeartbeat()
            runCatching { pullAndMerge() }.onFailure { _syncStatus.value = "동기화 실패: ${it.message?.take(120)}" }
        }
    }

    /** 1.0.66 — 로그인/가입 직후 첫 동기화(설정·API 키·얼굴·목소리 복원)가 끝날 때까지 잠깐 기다려 저장 확인 요약을 즉시 갱신한다 */
    private suspend fun awaitInitialSync() {
        runCatching { withTimeoutOrNull(INITIAL_SYNC_WAIT_MS) { initialSyncJob?.join() } }
    }

    private fun clearUserState() {
        _account.value = null
        pendingUpload = false
        uploadGeneration++
        settingsListener?.remove(); settingsListener = null
        devicesListener?.remove(); devicesListener = null
        commandListener?.remove(); commandListener = null
        heartbeatJob?.cancel(); heartbeatJob = null
        uploadJob?.cancel(); uploadJob = null
        initialSyncJob?.cancel(); initialSyncJob = null
        _devices.value = emptyList()
        _activeCommand.value = null
        _incoming.value = null
        _syncing.value = false
        _syncStatus.value = ""
        _lastSyncAt.value = 0L
        lastCloudDocAt = 0L
        // 1.0.66 — 게스트 상태에서는 저장 확인 요약도 비운다
        _syncSummary.value = SyncSummary()
        _remoteTrusted.value = app.settings.remoteTrusted
        runCatching { app.secure.put("google_oauth_token", null) }
        // 1.0.37 — 플러그인 공용 Google 토큰도 함께 해제
        runCatching { app.secure.put(PluginRegistry.KEY_GOOGLE, null) }
        prefs.edit()
            .remove("oauth_expiry").remove("google_plugins_linked").remove("google_plugins_email")
            .remove("plugins_at").remove("vault_at").remove("history_at")
            .remove("last_sync_at")
            .apply()
    }

    // ─────────────────────────── 구글 로그인 ───────────────────────────

    /**
     * 1.0.65 — 구글 OAuth 로그인 파라미터.
     *  - `prompt=select_account` 를 넣어야 로그아웃 뒤 다시 로그인할 때 Chrome 쿠키의 기존 계정으로 자동 로그인되지 않고
     *    **구글 계정 선택 화면**이 항상 먼저 뜬다 (계정 바꿔 로그인 버그 수정).
     */
    private fun googleProvider(selectAccount: Boolean = true): OAuthProvider {
        val builder = OAuthProvider.newBuilder(GOOGLE_PROVIDER_ID)
            .setScopes(
                listOf(
                    "email", "profile",
                    // 1.0.37 — 한 번 Google 로그인하면 Gmail·Docs·Drive·Sheets 플러그인이 같은 토큰을 자동 갱신하며 이어 쓴다
                    "https://www.googleapis.com/auth/gmail.send",
                    "https://www.googleapis.com/auth/gmail.readonly",
                    "https://www.googleapis.com/auth/drive.file",
                    "https://www.googleapis.com/auth/documents",
                    "https://www.googleapis.com/auth/spreadsheets",
                )
            )
        googleOAuthParams(selectAccount).forEach { (k, v) -> builder.addCustomParameter(k, v) }
        return builder.build()
    }

    /** 구글 로그인 (Gmail 발송 권한 포함). 성공하면 계정과 OAuth 토큰을 저장하고 동기화를 시작한다. */
    suspend fun signIn(activity: Activity): AccountInfo {
        // 1.0.66 — 게스트/이전 계정의 로컬 데이터와 섞이지 않게 리스너가 먼저 올리지 못하게 막는다
        suppressAuthListener = true
        val result = try {
            auth.startActivityForSignInWithProvider(activity, googleProvider()).await()
        } finally {
            suppressAuthListener = false
        }
        val user = result.user ?: throw IllegalStateException("구글 로그인 결과에 사용자 정보가 없습니다")
        val token = (result.credential as? OAuthCredential)?.accessToken?.takeIf { it.isNotBlank() }
        val acc = AccountInfo(user.uid, user.email.orEmpty(), user.displayName.orEmpty())
        if (_account.value?.uid != acc.uid) {
            // 1.0.67 — 다른 계정 흔적일 때만 이전 계정 데이터를 지우고, 한 번도 로그인한 적 없는 기기의
            //          로컬 API 키·설정은 보존한다(새 빈 계정이면 그대로 클라우드에 올라간다)
            prepareLocalForSignIn(acc)
            onSignedIn(acc)
        }
        // 1.0.66 — 정리(purgeLocalAccountData 의 SecureStore.clearAll) 뒤에 토큰을 저장해 방금 받은 토큰이 지워지지 않게 한다
        token?.let { saveOAuthToken(it) }
        awaitInitialSync()
        return acc
    }

    /**
     * 1.0.65 — 이메일/비밀번호 회원가입 (Firebase Auth).
     *  - 가입 성공 시 닉네임이 있으면 프로필 표시 이름으로 저장하고 계정 동기화를 시작한다.
     *  - 비밀번호가 약하거나 이미 가입된 이메일이면 [EmailAuthPolicy.messageFor] 로 읽기 쉬운 한국어 오류를 던진다.
     */
    suspend fun signUpWithEmail(email: String, password: String, displayName: String = ""): AccountInfo {
        val e = email.trim()
        val name = displayName.trim()
        EmailAuthPolicy.validateSignUp(e, password, displayName = name)?.let { throw IllegalArgumentException(it) }
        suppressAuthListener = true
        val result = try {
            auth.createUserWithEmailAndPassword(e, password).await()
        } catch (ex: Exception) {
            throw IllegalStateException(EmailAuthPolicy.messageFor(ex), ex)
        } finally {
            suppressAuthListener = false
        }
        val user = result.user ?: throw IllegalStateException("회원가입 결과에 사용자 정보가 없습니다")
        if (name.isNotBlank()) {
            runCatching {
                user.updateProfile(UserProfileChangeRequest.Builder().setDisplayName(name).build()).await()
            }
        }
        val acc = AccountInfo(user.uid, user.email.orEmpty(), name.ifBlank { user.displayName.orEmpty() })
        if (_account.value?.uid != acc.uid) {
            // 1.0.67 — 새로 가입한 빈 계정이면 로컬 API 키·설정을 그대로 유지해 클라우드로 올린다
            prepareLocalForSignIn(acc)
            onSignedIn(acc)
        } else _account.value = acc
        awaitInitialSync()
        return acc
    }

    /** 1.0.65 — 이메일/비밀번호 로그인. 실패 사유는 [EmailAuthPolicy.messageFor] 로 한국어 안내로 바꿔 던진다. */
    suspend fun signInWithEmail(email: String, password: String): AccountInfo {
        val e = email.trim()
        EmailAuthPolicy.validateLogin(e, password)?.let { throw IllegalArgumentException(it) }
        suppressAuthListener = true
        val result = try {
            auth.signInWithEmailAndPassword(e, password).await()
        } catch (ex: Exception) {
            throw IllegalStateException(EmailAuthPolicy.messageFor(ex), ex)
        } finally {
            suppressAuthListener = false
        }
        val user = result.user ?: throw IllegalStateException("로그인 결과에 사용자 정보가 없습니다")
        val acc = AccountInfo(user.uid, user.email.orEmpty(), user.displayName.orEmpty())
        if (_account.value?.uid != acc.uid) {
            prepareLocalForSignIn(acc)
            onSignedIn(acc)
        }
        awaitInitialSync()
        return acc
    }

    /**
     * 1.0.67 — 로그인/가입 직후 로컬 데이터 정리 정책 (`GuestIsolation.signInAction`).
     *  - `lastAccountUid` 가 **다른 계정**이면 그 계정의 잔여 데이터만 지운다(누수 방지를 위해 계정 상태도 먼저 비운다).
     *  - 한 번도 로그인한 적 없는 기기(`lastAccountUid == null`)의 로컬 API 키·설정은 절대 지우지 않는다.
     *    로그인한 계정의 클라우드가 비어 있으면(cloud == null) 첫 동기화([pullAndMerge])가 로컬 스냅샷을 그대로 올린다.
     */
    private suspend fun prepareLocalForSignIn(acc: AccountInfo) {
        val lastUid = prefs.getString(GuestIsolation.KEY_LAST_ACCOUNT_UID, null)
        val cloudEmpty = runCatching {
            val doc = db.collection("nexus_settings").document(acc.uid).get().await()
            doc.getString("enc_payload").isNullOrBlank() && doc.getString("settings").isNullOrBlank()
        }.getOrDefault(false)
        val action = GuestIsolation.signInAction(lastUid, acc.uid, cloudEmpty)
        if (action == GuestIsolation.SignInLocalAction.PURGE_PREVIOUS) {
            if (_account.value != null) clearUserState()
            purgeLocalAccountData()
        }
    }

    /**
     * 1.0.113 — 로그아웃해도 로컬 설정·API 키·금고·기억·대화 기록을 지우지 않는다.
     *  - 예전에는 signOut 즉시 로컬 계정 데이터를 전부 삭제해서, 아직 업로드되지 않은 최신 API 키·설정이
     *    같은 계정으로 다시 로그인했을 때 통째로 사라졌다(사용자: "또 api키 사라졌잖아" · "모든 설정 다 초기화됐다고").
     *  - 로그아웃 전(아직 auth.signOut() 전) 현재 로컬을 클라우드에 강제 백업해 다른 기기·재로그인에서 복원되게 하고,
     *    로컬 데이터는 그대로 보존한다. **다른 계정**으로 로그인할 때 prepareLocalForSignIn 의 PURGE_PREVIOUS 가 정리한다.
     */
    suspend fun signOut() {
        val uid = _account.value?.uid
        if (uid != null) {
            // 1.0.113 — 로그아웃 전에 현재 로컬 스냅샷(설정+API 키+extras)을 클라우드에 강제 백업
            val backedUp = runCatching {
                withTimeoutOrNull(SIGNOUT_BACKUP_TIMEOUT_MS) { pushSettings(localSnapshot()) } ?: error("로그아웃 백업 시간 초과")
                true
            }.getOrDefault(false)
            if (!backedUp) _syncStatus.value = "로그아웃 백업 실패 — 로컬 설정 보존됨"
            runCatching {
                db.collection("nexus_devices").document("${uid}_$deviceId")
                    .set(mapOf("online" to false, "lastSeen" to System.currentTimeMillis()), SetOptions.merge()).await()
            }
        }
        runCatching { auth.signOut() }
        clearUserState()
        // 1.0.113 — signOut 에서는 로컬 데이터를 지우지 않는다 (같은 계정 재로그인 시 그대로 병합 복원 · 다른 계정이면 signIn 때 PURGE_PREVIOUS)
    }

    /**
     * 1.0.65/1.0.66 — 로그아웃 · 계정 전환 · 게스트 격리 시 이전 계정 데이터가 남지 않게 로컬에서 모두 지운다.
     * 이 시점에는 `_account.value == null` 이라 각 저장소의 onChange 가 업로드를 다시 걸지 않는다.
     * (같은 계정으로 다시 로그인하면 Firestore 의 E2E 암호화 데이터에서 그대로 복원된다)
     */
    private fun purgeLocalAccountData() {
        runCatching { app.agent.stop() }
        runCatching { app.speaker.stop() }
        runCatching { app.vault.clear() }
        runCatching { app.plugins.clearForLogout() }
        runCatching { app.sessionStore.clear() }
        runCatching { app.memory.clear() }
        runCatching { app.voiceProfile.clear() }
        runCatching { app.faceProfile.clear() }
        runCatching { app.secure.clearAll() }
        runCatching { app.settings.resetToDefaults() }
        // 1.0.77 — resetToDefaults 의 bump() 가 scheduleUpload 를 타면서 localUpdatedAt 이 '지금'으로 찍힐 수 있다.
        //          로그아웃 직후 빈 로컬이 다른 계정의 클라우드보다 최신으로 보이지 않도록 0 으로 되돌린다.
        runCatching { app.settings.localUpdatedAt = 0L }
        runCatching { app.agent.clearChat() }
        pendingUpload = false
        uploadGeneration++
        prefs.edit()
            .remove("oauth_expiry").remove("google_plugins_linked").remove("google_plugins_email")
            .remove("plugins_at").remove("vault_at").remove("history_at")
            .remove("deleted_sessions_at")
            .remove("memory_at").remove("memory_scope_at")
            .remove("face_profile_at").remove("voice_profile_at")
            .remove("last_sync_at")
            .remove(GuestIsolation.KEY_LAST_ACCOUNT_UID)
            .putBoolean(GuestIsolation.KEY_PURGED_V66, true)
            .apply()
        _lastSyncAt.value = 0L
        _syncSummary.value = SyncSummary()
    }

    private fun saveOAuthToken(token: String) {
        app.secure.put("google_oauth_token", token)
        // 1.0.37 — 플러그인(Gmail·Docs·Drive)도 같은 토큰을 바로 쓸 수 있게 key_google 로 공유한다
        app.secure.put(PluginRegistry.KEY_GOOGLE, token)
        prefs.edit()
            .putLong("oauth_expiry", System.currentTimeMillis() + 3300_000L)
            .putBoolean("google_plugins_linked", true)
            .apply()
    }

    /** 1.0.37 — 지금 유효한 Google 액세스 토큰 (플러그인 공용) — 만료 전이면 자동으로 이어 쓴다 */
    fun currentGoogleToken(): String? =
        validAccessToken()
            ?: app.secure.get("google_oauth_token")?.takeIf { it.isNotBlank() }
            ?: app.secure.get(PluginRegistry.KEY_GOOGLE)?.takeIf { it.isNotBlank() }

    fun isGoogleLinked(): Boolean = !currentGoogleToken().isNullOrBlank()

    /**
     * 1.0.37 — 플러그인 카드의 [인앱 로그인 연결]: 한 번 Google 로그인해 두면 Gmail·Docs·Drive·Calendar 플러그인이
     * 매번 재로그인을 요구하지 않고 같은 토큰/세션을 자동 갱신하며 이어 쓴다.
     */
    suspend fun connectGoogleForPlugins(activity: Activity): String {
        val acc = _account.value ?: signIn(activity)
        val token = validAccessToken()
            ?: runCatching { refreshOAuthToken(activity) }.getOrNull()
            ?: app.secure.get("google_oauth_token").orEmpty()
        if (token.isNotBlank()) {
            app.secure.put(PluginRegistry.KEY_GOOGLE, token)
            prefs.edit()
                .putBoolean("google_plugins_linked", true)
                .putString("google_plugins_email", acc.email)
                .apply()
        }
        return acc.email
    }

    /** 1.0.37 — 토큰이 만료됐을 때 조용히 재로그인해 갱신하고 key_google 에도 반영한다 */
    suspend fun refreshGoogleForPlugins(activity: Activity): String? =
        runCatching {
            val t = refreshOAuthToken(activity)
            app.secure.put(PluginRegistry.KEY_GOOGLE, t)
            t
        }.getOrNull()

    private fun validAccessToken(): String? {
        val exp = prefs.getLong("oauth_expiry", 0L)
        if (exp <= System.currentTimeMillis() + 60_000L) return null
        return app.secure.get("google_oauth_token")?.takeIf { it.isNotBlank() }
    }

    /** 토큰이 없거나 만료됐을 때 다시 로그인 흐름으로 accessToken 만 새로 받는다 */
    private suspend fun refreshOAuthToken(activity: Activity): String {
        // 1.0.65 — 토큰 갱신은 이미 로그인한 계정을 이어 쓰는 것이므로 계정 선택 화면을 다시 띄우지 않는다
        val result = auth.startActivityForSignInWithProvider(activity, googleProvider(selectAccount = false)).await()
        val token = (result.credential as? OAuthCredential)?.accessToken
        if (token.isNullOrBlank()) throw IllegalStateException("Gmail 권한 토큰을 받지 못했어. 다시 로그인해줘.")
        saveOAuthToken(token)
        return token
    }

    // ─────────────────────────── 설정·모델·키 동기화 ───────────────────────────

    private fun localSnapshot(): SettingsSnapshot = app.settings.snapshot(app.secure.keyEntries())

    // ─────────── 1.0.56 — 같은 계정 전체 동기화 (플러그인 · 금고 · 대화 기록, E2E 암호화) ───────────

    fun onPluginsChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("plugins_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    fun onVaultChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("vault_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    fun onHistoryChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("history_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    /**
     * 1.0.113 — 대화방 삭제 직후: 삭제 묘비(deletedSessions)를 클라우드에 즉시 올린다.
     *  - 세션 전환의 onChatVisible pull 보다 삭제 기록이 먼저/함께 반영되도록 디바운스 없이 flush 한다.
     */
    fun onHistoryDeleted() {
        if (applyingRemote || _account.value == null) return
        val now = System.currentTimeMillis()
        prefs.edit().putLong("history_at", now).putLong("deleted_sessions_at", now).apply()
        scheduleUpload()
        flushPendingUpload()
    }

    /**
     * 1.0.112 — 한 턴(답변)이 끝나자마자 대화 기록을 디바운스에 기대지 않고 즉시 올린다.
     *  - 디바운스 타이머가 다음 변경으로 계속 취소되거나 앱이 종료되며 마지막 턴이 유실되는 문제 수리.
     */
    fun onTurnFinished() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("history_at", System.currentTimeMillis()).apply()
        scheduleUpload()
        flushPendingUpload()
    }

    /**
     * 1.0.112 — 세션 전환·채팅 화면 복귀 시 최신 클라우드 문서를 바로 한 번 당겨 대화 기록을 증분 pull 한다.
     *  (실시간 리스너는 앱이 살아있을 때만 강제되므로, 화면이 다시 보일 때 한 번 더 확인한다)
     */
    fun onChatVisible() {
        val uid = _account.value?.uid ?: return
        if (!pullInFlight.compareAndSet(false, true)) return
        ui.launch {
            try {
                runCatching {
                    val doc = db.collection("nexus_settings").document(uid).get().await()
                    if (!doc.exists()) return@runCatching
                    val cloudAt = cloudUpdatedAt(doc)
                    lastCloudDocAt = maxOf(lastCloudDocAt, cloudAt)
                    val cloudExtras = cloudExtrasOf(doc)
                    applyExtrasFromCloud(cloudExtras)
                    val cloud = cloudSnapshotOf(doc)
                    if (cloud != null && cloudAt > app.settings.localUpdatedAt) {
                        val merged = SettingsSync.merge(localSnapshot(), app.settings.localUpdatedAt, cloud, cloudAt)
                        applyMerged(merged, cloudAt)
                        markSynced(cloudAt)
                        publishSummary(merged, ExtrasSync.merge(localExtras(), cloudExtras), cloudAt)
                    }
                }
            } finally {
                pullInFlight.set(false)
            }
        }
    }

    /** 1.0.57 — 사용자 기억이 바뀌면 (기본·취향·맥락·직접 추가·삭제) 같은 계정으로 E2E 암호화 동기화 */
    fun onMemoryChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("memory_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    /** 1.0.57 — 기억 범위 4단계가 바뀌면 클라우드에 올린다 */
    fun onMemoryScopeChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("memory_scope_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    /** 1.0.65 — 자체 얼굴인식 프로필이 등록·삭제되면 같은 계정으로 E2E 암호화 동기화 */
    fun onFaceProfileChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("face_profile_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    /** 1.0.65 — 내 목소리 프로필이 등록·삭제되면 같은 계정으로 E2E 암호화 동기화 */
    fun onVoiceProfileChanged() {
        if (applyingRemote || _account.value == null) return
        prefs.edit().putLong("voice_profile_at", System.currentTimeMillis()).apply()
        scheduleUpload()
    }

    private fun localExtras(): CloudExtras = CloudExtras(
        plugins = app.plugins.states.value,
        pluginsAt = prefs.getLong("plugins_at", 0L),
        vaultJson = app.vault.exportJson(),
        vaultAt = prefs.getLong("vault_at", 0L),
        historyJson = app.sessionStore.exportJsonForCloud(),
        historyAt = prefs.getLong("history_at", 0L),
        memoryJson = app.memory.exportJson(),
        memoryAt = prefs.getLong("memory_at", 0L),
        memoryScope = app.settings.memoryScope.name,
        memoryScopeAt = prefs.getLong("memory_scope_at", 0L),
        crossChatMemory = app.settings.crossChatMemory,
        faceProfileJson = app.faceProfile.exportJson(),
        faceProfileAt = prefs.getLong("face_profile_at", 0L),
        voiceProfileJson = app.voiceProfile.exportJson(),
        voiceProfileAt = prefs.getLong("voice_profile_at", 0L),
        // 1.0.113 — 삭제 묘비도 같은 계정으로 동기화해 다른 기기에서도 삭제된 대화가 사라지게 한다
        deletedSessionsJson = app.sessionStore.deletedSessionsJson(),
        deletedSessionsAt = prefs.getLong("deleted_sessions_at", 0L),
    )

    /** 클라우드의 enc_extras(복호화됨)를 현재 기기 상태와 병합해 적용한다 */
    private fun applyExtrasFromCloud(cloud: CloudExtras?) {
        if (cloud == null) return
        var pushBack = false
        val local = localExtras()
        val merged = ExtrasSync.merge(local, cloud)
        applyingRemote = true
        try {
            if (merged.plugins != local.plugins) app.plugins.applyStates(merged.plugins)
            if (cloud.vaultAt > local.vaultAt && merged.vaultJson != local.vaultJson) app.vault.applyJson(merged.vaultJson)
            // 1.0.113 — 다른 기기의 삭제 묘비를 로컬에 먼저 반영한 뒤 대화 기록을 합집합 병합한다
            app.sessionStore.applyTombstones(merged.deletedSessionsJson)
            if (merged.historyJson != local.historyJson) app.sessionStore.mergeFromCloud(merged.historyJson)
            // 1.0.112 — 내 기기에만 있던 메시지·최신 변경을 클라우드로 다시 올려야 다른 기기에도 보인다
            if (ExtrasSync.hasLocalOnlyHistory(app.sessionStore.exportJsonForCloud(), cloud.historyJson)) pushBack = true
            // 1.0.113 — 내 기기의 삭제 묘비가 클라우드보다 최신/누락이면 즉시 되돌려 올린다
            if (ExtrasSync.hasLocalOnlyDeletedSessions(local.deletedSessionsJson, cloud.deletedSessionsJson)) pushBack = true
            // 1.0.57 — 기억은 글자 기준으로 합쳐 두 기기에서 추가한 항목이 서로 사라지지 않게 한다
            if (cloud.memoryJson.isNotBlank() && cloud.memoryJson != "[]") app.memory.mergeFromCloud(cloud.memoryJson)
            // 1.0.57 — 기억 범위는 더 최근에 바꾼 기기 설정을 따른다
            if (cloud.memoryScopeAt > local.memoryScopeAt) {
                val scope = MemoryScope.fromName(merged.memoryScope)
                if (app.settings.memoryScope != scope) app.settings.memoryScope = scope
                // 1.0.107 — 채팅방 간 기억 공유 설정도 최신 기기 값을 따른다
                if (app.settings.crossChatMemory != merged.crossChatMemory) app.settings.crossChatMemory = merged.crossChatMemory
            }
            // 1.0.65 — 얼굴인식 프로필 · 내 목소리 프로필도 계정 따라 내려와 복원한다
            if (cloud.faceProfileAt > local.faceProfileAt) app.faceProfile.applyJson(merged.faceProfileJson)
            if (cloud.voiceProfileAt > local.voiceProfileAt) app.voiceProfile.applyJson(merged.voiceProfileJson)
        } finally {
            applyingRemote = false
        }
        prefs.edit()
            .putLong("plugins_at", merged.pluginsAt)
            .putLong("vault_at", maxOf(merged.vaultAt, local.vaultAt))
            .putLong("history_at", merged.historyAt)
            .putLong("deleted_sessions_at", maxOf(merged.deletedSessionsAt, local.deletedSessionsAt))
            .putLong("memory_at", maxOf(merged.memoryAt, local.memoryAt))
            .putLong("memory_scope_at", maxOf(merged.memoryScopeAt, local.memoryScopeAt))
            .putLong("face_profile_at", maxOf(merged.faceProfileAt, local.faceProfileAt))
            .putLong("voice_profile_at", maxOf(merged.voiceProfileAt, local.voiceProfileAt))
            .apply()
        // 1.0.112 — 로컬에만 있는 대화 메시지가 있으면 병합 결과를 클라우드에 되돌려 올린다
        if (pushBack && !applyingRemote) {
            prefs.edit().putLong("history_at", System.currentTimeMillis()).apply()
            scheduleUpload()
        }
    }

    private fun cloudExtrasOf(doc: DocumentSnapshot): CloudExtras? {
        val enc = doc.getString("enc_extras") ?: return null
        val uid = _account.value?.uid ?: doc.getString("uid") ?: return null
        val raw = CloudCrypto.decryptForUid(enc, uid) ?: return null
        return CloudExtras.fromJson(raw)
    }

    /**
     * 설정 화면에서 값이 바뀔 때마다 호출된다 (Settings/SecureStore 의 onChange). 잠깐 모아서 한 번 올린다.
     * 1.0.77 —
     *  - 로그인 여부와 무관하게 무조건 `localUpdatedAt` 을 먼저 기록한다. (미로그인 중 저장한 설정·API 키가
     *    나중에 로그인했을 때 예전/빈 클라우드 스냅샷에 덮여 날아가지 않게 한다)
     *  - 로그인 상태면 250ms 디바운스 뒤 올린다. 앱이 백그라운드로 가면 [onBackground] 가 즉시 flush 한다.
     */
    fun scheduleUpload() {
        if (applyingRemote) return
        app.settings.localUpdatedAt = System.currentTimeMillis()
        if (_account.value == null) return
        pendingUpload = true
        val gen = ++uploadGeneration
        uploadJob?.cancel()
        uploadJob = ui.launch {
            delay(UPLOAD_DEBOUNCE_MS)
            runPendingUpload(gen)
        }
    }

    /** 1.0.77 — 앱이 백그라운드로 들어가기 전에 대기 중인 업로드를 지금 바로 실행한다 */
    fun onBackground() {
        flushPendingUpload()
    }

    /** 1.0.77 — 대기 중인 설정 업로드가 있으면 디바운스를 기다리지 않고 즉시 올린다 */
    fun flushPendingUpload() {
        if (applyingRemote) return
        if (_account.value == null) { pendingUpload = false; return }
        if (!pendingUpload) return
        val gen = uploadGeneration
        uploadJob?.cancel()
        uploadJob = ui.launch { runPendingUpload(gen) }
    }

    private suspend fun runPendingUpload(gen: Long) {
        if (applyingRemote) return
        if (_account.value == null) return
        // 1.0.41 — 오프라인일 때는 동기화 실패를 내지 않고 조용히 건너뛴다 (인터넷이 돌아오면 다음에 올린다)
        if (!runCatching { app.router.isOnline() }.getOrDefault(true)) return
        try {
            pushSettings(localSnapshot())
            if (uploadGeneration == gen) pendingUpload = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _syncStatus.value = "동기화 실패: ${e.message?.take(120)}"
        }
    }

    private suspend fun pushSettings(snap: SettingsSnapshot) {
        val acc = _account.value ?: return
        val now = System.currentTimeMillis()
        // 1.0.56 — 설정·API 키·금고·대화 기록·플러그인 상태를 모두 AES-256-GCM 으로 암호화해 올린다
        val keyMap = JSONObject()
        snap.keys.forEach { (k, v) -> keyMap.put(k, v) }
        val packed = JSONObject().put("settings", snap.settingsJson()).put("keys", keyMap).toString()
        val encPayload = CloudCrypto.encryptForUid(packed, acc.uid)
        // 1.0.113 — 문서 전체(1MiB) 예산 안에서 대화 기록을 잘라 올린다.
        //          대화 기록이 커져 문서 쓰기가 통째로 실패하면 설정·API 키까지 사라지던 치명 버그 방지.
        val extrasBudget = CloudDocBudget.extrasBudgetChars(encPayload.length)
        val baseExtras = localExtras().copy(historyJson = "[]")
        val baseBytes = baseExtras.toJson().toByteArray(Charsets.UTF_8).size
        val plainBudget = CloudDocBudget.extrasPlainBytes(extrasBudget)
        var histBudget = CloudDocBudget.historyBytesBudget(baseBytes, plainBudget)
        var extras = baseExtras.copy(historyJson = app.sessionStore.exportJsonForCloud(histBudget))
        var encExtras = CloudCrypto.encryptForUid(extras.toJson(), acc.uid)
        var shrink = 0
        while (!CloudDocBudget.fits(encPayload.length, encExtras.length) && histBudget > 0 && shrink < 8) {
            histBudget /= 2
            extras = baseExtras.copy(historyJson = app.sessionStore.exportJsonForCloud(histBudget))
            encExtras = CloudCrypto.encryptForUid(extras.toJson(), acc.uid)
            shrink++
        }
        if (!CloudDocBudget.fits(encPayload.length, encExtras.length)) {
            // 1.0.113 — 기록을 비워도 넘치면 빈 로컬로 덮어쓰지 않고 실패를 그대로 드러낸다
            throw IllegalStateException("클라우드 문서 용량 초과 (${encPayload.length + encExtras.length}자)")
        }
        db.collection("nexus_settings").document(acc.uid).set(
            mapOf(
                "uid" to acc.uid,
                "enc_payload" to encPayload,
                "enc_extras" to encExtras,
                "encVersion" to 1,
                "updatedAt" to now,
                "updatedByDevice" to deviceId,
                "updatedByDeviceName" to app.settings.deviceName,
                "schema" to 2,
            )
        ).await()
        app.settings.localUpdatedAt = now
        markSynced(now)
        // 1.0.66 — 실제로 올라간 스냅샷·extras 로 "클라우드 저장 확인" 요약을 즉시 갱신한다
        publishSummary(snap, extras, now)
    }

    /** 1.0.66 — 클라우드 저장 확인 요약 StateFlow 갱신 */
    private fun publishSummary(snap: SettingsSnapshot?, extras: CloudExtras?, at: Long) {
        _syncSummary.value = SyncSummary.from(
            snapshot = snap, extras = extras, syncedAt = at,
            synced = snap != null, deviceName = app.settings.deviceName,
        )
    }

    private fun markSynced(at: Long) {
        if (at <= 0L) return
        prefs.edit().putLong("last_sync_at", at).apply()
        _lastSyncAt.value = at
        _syncStatus.value = "동기화됨 · " + SimpleDateFormat("HH:mm:ss", Locale.KOREAN).format(Date(at))
    }

    private fun cloudSnapshotOf(doc: DocumentSnapshot): SettingsSnapshot? {
        if (!doc.exists()) return null
        // 1.0.56 — 새 형식: enc_payload(AES-256-GCM) 복호화. 같은 계정(uid)이면 어느 기기에서나 자동 복호화
        val enc = doc.getString("enc_payload")
        if (enc != null) {
            val uid = _account.value?.uid ?: doc.getString("uid") ?: return null
            val raw = CloudCrypto.decryptForUid(enc, uid) ?: return null
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val keys = mutableMapOf<String, String>()
            o.optJSONObject("keys")?.let { km -> km.keys().forEach { k -> keys[k] = km.optString(k) } }
            return SettingsSync.parseCloud(o.optString("settings", null), keys)
        }
        // 예전 평문 형식도 읽어 온 뒤(다음 저장 시 암호문으로 자동 전환)
        val raw = doc.getString("settings") ?: return null
        @Suppress("UNCHECKED_CAST")
        val rawKeys = doc.get("keys") as? Map<String, Any?> ?: emptyMap()
        val keys = rawKeys.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
        return SettingsSync.parseCloud(raw, keys)
    }

    private fun cloudUpdatedAt(doc: DocumentSnapshot): Long = doc.getLong("updatedAt") ?: 0L

    private fun applyMerged(m: SettingsSnapshot, at: Long) {
        applyingRemote = true
        try {
            app.settings.applySnapshot(m)
            app.secure.applyKeyEntries(m.keys)
            app.router.resetCooldowns()
        } finally {
            applyingRemote = false
        }
        app.settings.localUpdatedAt = at
    }

    /** 로그인 직후: 클라우드가 비어 있으면 로컬 설정을 올리고, 있으면 최신 기준으로 병합한다 */
    private suspend fun pullAndMerge() {
        val acc = _account.value ?: return
        _syncing.value = true
        try {
            val doc = db.collection("nexus_settings").document(acc.uid).get().await()
            val cloud = cloudSnapshotOf(doc)
            // 1.0.113 — 문서에 enc_payload 가 있는데 복호화·파싱 실패면 빈 로컬로 덮어쓰지 않는다
            val cloudKind = CloudSettingsGuard.classify(
                exists = doc.exists(),
                hasEncPayload = !doc.getString("enc_payload").isNullOrBlank(),
                hasPlainSettings = !doc.getString("settings").isNullOrBlank(),
                cloudDecoded = cloud != null,
            )
            if (CloudSettingsGuard.isUnreadable(cloudKind)) {
                _syncStatus.value = CloudSettingsGuard.UNREADABLE_MESSAGE
                return
            }
            val cloudAt = cloudUpdatedAt(doc)
            val local = localSnapshot()
            val localAt = app.settings.localUpdatedAt
            val extrasBefore = localExtras()
            val cloudExtras = cloudExtrasOf(doc)
            applyExtrasFromCloud(cloudExtras)
            val localAfter = localExtras()
            val extrasChanged = localAfter != extrasBefore
            if (cloud == null) {
                pushSettings(local)
                return
            }
            val merged = SettingsSync.merge(local, localAt, cloud, cloudAt)
            if (cloudAt >= localAt) {
                applyMerged(merged, cloudAt)
                if (merged.keys != cloud.keys || merged.catalogs != cloud.catalogs || extrasChanged) pushSettings(merged) else {
                    markSynced(cloudAt)
                    // 1.0.66 — 클라우드에서 복원만 한 경우도 저장 확인 요약을 즉시 갱신한다
                    publishSummary(merged, ExtrasSync.merge(localAfter, cloudExtras), cloudAt)
                }
            } else {
                pushSettings(merged)
            }
        } finally {
            _syncing.value = false
        }
    }

    /** 설정 화면의 '지금 동기화' 버튼 */
    suspend fun syncNow() {
        val acc = _account.value ?: throw IllegalStateException("구글 로그인을 먼저 해줘")
        _syncing.value = true
        try {
            val doc = db.collection("nexus_settings").document(acc.uid).get().await()
            val cloud = cloudSnapshotOf(doc)
            // 1.0.113 — 복호화 실패한 클라우드 문서를 빈 로컬로 덮어쓰지 않는다
            val cloudKind = CloudSettingsGuard.classify(
                exists = doc.exists(),
                hasEncPayload = !doc.getString("enc_payload").isNullOrBlank(),
                hasPlainSettings = !doc.getString("settings").isNullOrBlank(),
                cloudDecoded = cloud != null,
            )
            if (CloudSettingsGuard.isUnreadable(cloudKind)) {
                _syncStatus.value = CloudSettingsGuard.UNREADABLE_MESSAGE
                return
            }
            val cloudAt = cloudUpdatedAt(doc)
            val local = localSnapshot()
            val localAt = app.settings.localUpdatedAt
            applyExtrasFromCloud(cloudExtrasOf(doc))
            val merged = SettingsSync.merge(local, localAt, cloud, cloudAt)
            if (cloud != null && cloudAt >= localAt) applyMerged(merged, cloudAt)
            pushSettings(merged)
        } finally {
            _syncing.value = false
        }
    }

    /** 앱이 앞으로 나올 때: 마지막 접속 갱신 + 클라우드가 더 최신이면 당겨온다 */
    fun onForeground() {
        val uid = _account.value?.uid ?: return
        // 1.0.112 — 백그라운드에서 못 올린 변경이 있으면 복귀하자마자 다시 올린다
        if (pendingUpload) flushPendingUpload()
        ui.launch {
            runCatching {
                db.collection("nexus_devices").document("${uid}_$deviceId")
                    .set(mapOf("online" to true, "lastSeen" to System.currentTimeMillis()), SetOptions.merge()).await()
            }
            runCatching {
                val doc = db.collection("nexus_settings").document(uid).get().await()
                val cloudExtras = cloudExtrasOf(doc)
                // 1.0.112 — 대화 기록(extras)은 시계 오차와 무관하게 항상 최신 문서와 합집합 병합한다
                lastCloudDocAt = maxOf(lastCloudDocAt, cloudUpdatedAt(doc))
                applyExtrasFromCloud(cloudExtras)
                val cloud = cloudSnapshotOf(doc) ?: return@runCatching
                val cloudAt = cloudUpdatedAt(doc)
                if (cloudAt > app.settings.localUpdatedAt) {
                    val merged = SettingsSync.merge(localSnapshot(), app.settings.localUpdatedAt, cloud, cloudAt)
                    applyMerged(merged, cloudAt)
                    markSynced(cloudAt)
                    publishSummary(merged, ExtrasSync.merge(localExtras(), cloudExtras), cloudAt)
                }
            }
        }
    }

    /** 다른 기기가 설정을 올리면 실시간으로 받아 적용한다 */
    private fun startSettingsListener(uid: String) {
        settingsListener?.remove()
        settingsListener = db.collection("nexus_settings").document(uid)
            .addSnapshotListener { doc, err ->
                if (err != null || doc == null || !doc.exists()) return@addSnapshotListener
                if (doc.metadata.hasPendingWrites()) return@addSnapshotListener
                if (doc.getString("updatedByDevice") == deviceId) return@addSnapshotListener
                val cloudAt = cloudUpdatedAt(doc)
                // 1.0.112 — 다른 기기의 새 쓰기이면 내 localUpdatedAt·시계와 비교하지 않고 항상 대화 기록을 합쳐 당긴다
                if (cloudAt <= lastCloudDocAt) return@addSnapshotListener
                lastCloudDocAt = cloudAt
                ui.launch {
                    runCatching {
                        val cloudExtras = cloudExtrasOf(doc)
                        applyExtrasFromCloud(cloudExtras)
                        val cloud = cloudSnapshotOf(doc)
                        if (cloud != null && cloudAt > app.settings.localUpdatedAt) {
                            val merged = SettingsSync.merge(localSnapshot(), app.settings.localUpdatedAt, cloud, cloudAt)
                            applyMerged(merged, cloudAt)
                            markSynced(cloudAt)
                            publishSummary(merged, ExtrasSync.merge(localExtras(), cloudExtras), cloudAt)
                        }
                    }.onFailure { _syncStatus.value = "동기화 실패: ${it.message?.take(120)}" }
                }
            }
    }

    // ─────────────────────────── 기기 등록 & heartbeat ───────────────────────────

    private suspend fun registerDevice() {
        val acc = _account.value ?: return
        val now = System.currentTimeMillis()
        db.collection("nexus_devices").document("${acc.uid}_$deviceId").set(
            mapOf(
                "uid" to acc.uid,
                "deviceId" to deviceId,
                "deviceName" to app.settings.deviceName,
                "platform" to "android",
                "model" to Build.MODEL,
                "online" to true,
                "lastSeen" to now,
                "remoteTrusted" to app.settings.remoteTrusted,
                "updatedAt" to now,
            ),
            SetOptions.merge(),
        ).await()
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = ui.launch {
            while (true) {
                val uid = _account.value?.uid ?: break
                runCatching {
                    db.collection("nexus_devices").document("${uid}_$deviceId").set(
                        mapOf(
                            "online" to true,
                            "lastSeen" to System.currentTimeMillis(),
                            "deviceName" to app.settings.deviceName,
                        ),
                        SetOptions.merge(),
                    ).await()
                }
                delay(25_000L)
            }
        }
    }

    /** 기기 이름을 바꾸면 기기 문서에도 반영한다 */
    suspend fun updateDeviceName(name: String) {
        app.settings.deviceName = name
        val acc = _account.value ?: return
        runCatching {
            db.collection("nexus_devices").document("${acc.uid}_$deviceId")
                .set(mapOf("deviceName" to app.settings.deviceName), SetOptions.merge()).await()
        }
    }

    private fun deviceFromDoc(d: DocumentSnapshot): DeviceInfo? {
        val uid = d.getString("uid") ?: return null
        val id = d.getString("deviceId") ?: return null
        return DeviceInfo(
            deviceId = id,
            deviceName = d.getString("deviceName")?.takeIf { it.isNotBlank() } ?: d.getString("model").orEmpty().ifBlank { "기기" },
            platform = d.getString("platform") ?: "android",
            online = d.getBoolean("online") ?: false,
            remoteTrusted = d.getBoolean("remoteTrusted") ?: false,
            lastSeen = d.getLong("lastSeen") ?: 0L,
            model = d.getString("model").orEmpty(),
            uid = uid,
            isMe = id == deviceId,
        )
    }

    private fun startDevicesListener(uid: String) {
        devicesListener?.remove()
        devicesListener = db.collection("nexus_devices").whereEqualTo("uid", uid)
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    _syncStatus.value = "기기 목록 오류: ${err.message?.take(100)}"
                    return@addSnapshotListener
                }
                val list = snap?.documents?.mapNotNull { deviceFromDoc(it) }.orEmpty().sortedBy { it.deviceName }
                _devices.value = list
                list.firstOrNull { it.deviceId == deviceId }?.let { me ->
                    if (me.remoteTrusted != app.settings.remoteTrusted) {
                        app.settings.remoteTrusted = me.remoteTrusted
                        _remoteTrusted.value = me.remoteTrusted
                        if (me.remoteTrusted) startCommandListener(uid)
                    }
                }
            }
    }

    // ─────────────────────────── 메일 6자리 코드 인증 ───────────────────────────

    /** 무작위 6자리 코드를 만들어 사용자 본인 이메일로 보내고, 해시·만료(10분)만 Firestore 에 저장한다 */
    suspend fun requestAuthCode(activity: Activity) {
        val acc = _account.value
        _authCodeUi.value = _authCodeUi.value.copy(busy = true, message = "", messageOk = false)
        try {
            if (acc == null) throw IllegalStateException("구글 로그인을 먼저 해줘")
            val email = acc.email.takeIf { it.isNotBlank() } ?: throw IllegalStateException("계정 이메일에 접근할 수 없어")
            var token = validAccessToken() ?: refreshOAuthToken(activity)
            val code = AuthCodeUtil.generateCode(SecureRandom())
            val now = System.currentTimeMillis()
            val expiresAt = now + AuthCodeUtil.TTL_MS
            db.collection("nexus_auth_codes").document("${acc.uid}_$deviceId").set(
                mapOf(
                    "uid" to acc.uid,
                    "deviceId" to deviceId,
                    "deviceName" to app.settings.deviceName,
                    "email" to email,
                    "codeHash" to AuthCodeUtil.hashCode(code, deviceId),
                    "createdAt" to now,
                    "expiresAt" to expiresAt,
                    "used" to false,
                )
            ).await()
            val raw = AuthCodeUtil.buildGmailRaw(email, code, app.settings.deviceName, 10)
            var status = sendGmail(token, raw)
            if (status == 401 || status == 403) {
                // 토큰 만료/권한 문제 → 다시 로그인으로 토큰을 새로 받아 한 번 더
                token = refreshOAuthToken(activity)
                prefs.edit().putLong("oauth_expiry", System.currentTimeMillis() + 3300_000L).apply()
                status = sendGmail(token, raw)
            }
            if (status != 200) {
                throw IllegalStateException("Gmail 발송 실패 ($status) ${lastGmailError.take(160)}")
            }
            _authCodeUi.value = AuthCodeUi(
                busy = false, sentTo = email, expiresAt = expiresAt,
                message = "인증 코드를 $email 로 보냈어. 메일함에서 6자리 코드를 확인해줘.", messageOk = true,
            )
        } catch (e: CancellationException) {
            _authCodeUi.value = _authCodeUi.value.copy(busy = false, message = "취소됐어.", messageOk = false)
        } catch (e: Exception) {
            _authCodeUi.value = _authCodeUi.value.copy(
                busy = false, message = (e.message ?: e.javaClass.simpleName).take(240), messageOk = false,
            )
        }
    }

    private suspend fun sendGmail(accessToken: String, raw: String): Int = withContext(Dispatchers.IO) {
        val body = JSONObject().put("raw", raw).toString()
        val req = Request.Builder()
            .url("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
            .header("Authorization", "Bearer $accessToken")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        app.http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) lastGmailError = text.take(300)
            resp.code
        }
    }

    /** 사용자가 메일에서 본 6자리 코드를 확인하면 이 기기의 원격 제어를 켠다 */
    suspend fun verifyAuthCode(input: String) {
        val acc = _account.value
        _authCodeUi.value = _authCodeUi.value.copy(busy = true, message = "", messageOk = false)
        try {
            if (acc == null) throw IllegalStateException("구글 로그인을 먼저 해줘")
            val doc = db.collection("nexus_auth_codes").document("${acc.uid}_$deviceId").get().await()
            if (!doc.exists()) {
                _authCodeUi.value = _authCodeUi.value.copy(busy = false, message = "먼저 '메일로 인증 코드 받기'를 눌러줘.", messageOk = false)
                return
            }
            when (AuthCodeUtil.verify(input, deviceId, doc.getString("codeHash"), doc.getLong("expiresAt") ?: 0L, System.currentTimeMillis())) {
                AuthCodeUtil.Verify.OK -> {
                    val now = System.currentTimeMillis()
                    db.collection("nexus_devices").document("${acc.uid}_$deviceId")
                        .set(mapOf("remoteTrusted" to true, "trustedAt" to now), SetOptions.merge()).await()
                    runCatching {
                        db.collection("nexus_auth_codes").document("${acc.uid}_$deviceId")
                            .set(mapOf("used" to true, "usedAt" to now), SetOptions.merge()).await()
                    }
                    app.settings.remoteTrusted = true
                    _remoteTrusted.value = true
                    startCommandListener(acc.uid)
                    _authCodeUi.value = AuthCodeUi(
                        busy = false, sentTo = _authCodeUi.value.sentTo,
                        message = "인증 완료! 이제 이 기기로 다른 기기를 조종하거나, 다른 기기의 명령을 받을 수 있어.", messageOk = true,
                    )
                }
                AuthCodeUtil.Verify.EXPIRED -> _authCodeUi.value = _authCodeUi.value.copy(busy = false, message = "코드가 만료됐어. 다시 받아줘.", messageOk = false)
                AuthCodeUtil.Verify.WRONG -> _authCodeUi.value = _authCodeUi.value.copy(busy = false, message = "코드가 맞지 않아. 메일을 다시 확인해줘.", messageOk = false)
                AuthCodeUtil.Verify.INVALID -> _authCodeUi.value = _authCodeUi.value.copy(busy = false, message = "6자리 숫자를 입력해줘.", messageOk = false)
            }
        } catch (e: CancellationException) {
            _authCodeUi.value = _authCodeUi.value.copy(busy = false, message = "취소됐어.", messageOk = false)
        } catch (e: Exception) {
            _authCodeUi.value = _authCodeUi.value.copy(
                busy = false, message = ("확인 실패: " + (e.message ?: e.javaClass.simpleName)).take(240), messageOk = false,
            )
        }
    }

    suspend fun revokeTrust() {
        val acc = _account.value ?: return
        runCatching {
            db.collection("nexus_devices").document("${acc.uid}_$deviceId")
                .set(mapOf("remoteTrusted" to false, "trustedAt" to 0L), SetOptions.merge()).await()
        }
        app.settings.remoteTrusted = false
        _remoteTrusted.value = false
        commandListener?.remove(); commandListener = null
        _authCodeUi.value = AuthCodeUi(message = "원격 제어를 꺼 두었어. 다시 쓰려면 코드를 새로 받아야 해.", messageOk = true)
    }

    // ─────────────────────────── 원격 제어: 보내기 ───────────────────────────

    /** 자연어 명령이 다른 기기를 지목했는지 판단 */
    fun routeRemote(prompt: String): RemoteRoute {
        if (_account.value == null) return RemoteRoute.Local
        return RemoteRouter.resolve(prompt, _devices.value, deviceId, app.settings.remoteTrusted, System.currentTimeMillis())
    }

    /**
     * 대상 기기에 원격 명령을 보내고, 그 기기가 끝낼 때까지(또는 응답이 없을 때까지) 결과를 기다린다.
     * [onUpdate] 로 대기·실행·진행 상황이 실시간으로 전달된다.
     */
    suspend fun sendRemoteCommand(
        target: DeviceInfo,
        prompt: String,
        onUpdate: (RemoteCommandInfo) -> Unit = {},
    ): RemoteCommandInfo {
        val acc = _account.value ?: throw IllegalStateException("구글 로그인이 필요해")
        val docRef = db.collection("nexus_commands").document()
        val now = System.currentTimeMillis()
        docRef.set(
            mapOf(
                "uid" to acc.uid,
                "fromDeviceId" to deviceId,
                "fromDeviceName" to app.settings.deviceName,
                "targetDeviceId" to target.deviceId,
                "targetDeviceName" to target.deviceName,
                "prompt" to prompt,
                "status" to "pending",
                "progress" to "",
                "resultText" to "",
                "createdAt" to now,
            )
        ).await()

        val latest = AtomicReference(RemoteCommandInfo(id = docRef.id, targetName = target.deviceName, prompt = prompt, status = "pending"))
        _activeCommand.value = latest.get()
        val finished = AtomicBoolean(false)

        suspend fun markTimeout(reason: String) {
            val cur = latest.get()
            runCatching {
                docRef.set(
                    mapOf("status" to "timeout", "resultText" to reason, "finishedAt" to System.currentTimeMillis()),
                    SetOptions.merge(),
                ).await()
            }
            latest.set(cur.copy(status = "timeout", resultText = reason))
        }

        val result = suspendCancellableCoroutine { cont ->
            var reg: ListenerRegistration? = null
            var watchdog: Job? = null
            fun finish(info: RemoteCommandInfo) {
                if (!finished.compareAndSet(false, true)) return
                runCatching { reg?.remove() }
                watchdog?.cancel()
                _activeCommand.value = info
                if (cont.isActive) cont.resume(info)
            }
            reg = docRef.addSnapshotListener { snap, _ ->
                if (snap == null || !snap.exists()) return@addSnapshotListener
                val st = snap.getString("status") ?: "pending"
                val info = RemoteCommandInfo(
                    id = docRef.id, targetName = target.deviceName, prompt = prompt, status = st,
                    progress = snap.getString("progress").orEmpty(),
                    resultText = snap.getString("resultText").orEmpty(),
                )
                latest.set(info)
                if (st == "done" || st == "error" || st == "timeout" || st == "cancelled") finish(info)
                else runCatching { onUpdate(info) }
            }
            watchdog = ui.launch {
                delay(25_000L)
                if (finished.get()) return@launch
                if (latest.get().status == "pending") {
                    val fresh = runCatching { docRef.get().await() }.getOrNull()
                    val st = fresh?.getString("status") ?: latest.get().status
                    if (st == "pending") {
                        markTimeout("${target.deviceName}이(가) 응답하지 않아. 그 기기에서 NOX 앱이 열려 있는지, 같은 계정으로 로그인돼 있는지, 원격 제어 인증이 켜져 있는지 확인해줘.")
                        finish(latest.get())
                        return@launch
                    }
                }
                // 1.0.120 — 작업 시간 제한(15분) 제거: 실행 중인 원격 명령은 장시간 작업과 충돌하지 않게 12시간까지 기다린다
                delay(REMOTE_RUNNING_TIMEOUT_MS)
                if (!finished.get() && latest.get().status == "running") {
                    markTimeout("${target.deviceName}에서 작업이 제한 시간 안에 끝나지 않았어.")
                    finish(latest.get())
                }
            }
            cont.invokeOnCancellation {
                runCatching { reg?.remove() }
                watchdog?.cancel()
            }
        }
        _activeCommand.value = result
        return result
    }

    // ─────────────────────────── 원격 제어: 받기 ───────────────────────────

    private fun startCommandListener(uid: String) {
        commandListener?.remove()
        commandListener = db.collection("nexus_commands")
            .whereEqualTo("uid", uid)
            .whereEqualTo("targetDeviceId", deviceId)
            .whereEqualTo("status", "pending")
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    _syncStatus.value = "원격 명령 수신 오류: ${err.message?.take(100)}"
                    return@addSnapshotListener
                }
                snap?.documents?.forEach { doc ->
                    val prompt = doc.getString("prompt").orEmpty()
                    if (handledCommands.add(doc.id)) {
                        ui.launch { receiveCommand(doc.id, prompt, doc.getString("fromDeviceName").orEmpty()) }
                    }
                }
            }
    }

    private suspend fun receiveCommand(id: String, prompt: String, fromName: String) {
        // 메일 코드 인증을 마친 기기만 원격 명령을 받는다
        if (!app.settings.remoteTrusted) {
            handledCommands.remove(id)
            return
        }
        if (prompt.isBlank()) {
            runCatching { db.collection("nexus_commands").document(id).set(mapOf("status" to "error", "resultText" to "빈 명령"), SetOptions.merge()).await() }
            return
        }
        commandMutex.withLock {
            // 다른 작업 중이면 끝날 때까지 잠깐 기다린다
            if (app.agent.state.value.running) {
                withTimeoutOrNull(120_000L) { app.agent.state.first { !it.running } }
            }
            val started = System.currentTimeMillis()
            runCatching {
                db.collection("nexus_commands").document(id)
                    .set(mapOf("status" to "running", "startedAt" to started, "progress" to "명령을 분석하는 중"), SetOptions.merge()).await()
            }
            _incoming.value = RemoteCommandInfo(id = id, targetName = app.settings.deviceName, prompt = prompt, status = "running")
            val progressJob = ui.launch {
                var last = ""
                app.agent.state.collect { s ->
                    if (!s.running) return@collect
                    val line = buildString {
                        append(s.status.ifBlank { "실행 중" })
                        if (s.thought.isNotBlank() && s.thought != s.status) append(" · ").append(s.thought)
                        if (s.progress.isNotBlank()) append(" · ").append(s.progress)
                    }.replace(Regex("\\s+"), " ").take(180)
                    if (line.isNotBlank() && line != last) {
                        last = line
                        runCatching {
                            db.collection("nexus_commands").document(id).set(mapOf("progress" to line), SetOptions.merge())
                        }
                    }
                }
            }
            val outcome = try {
                // 1.0.78 — 다른 기기 원격 명령을 받으면 화면이 잠겨 있어도 저장된 기기 PIN 으로 먼저 잠금을 해제한다
                runCatching { DeviceTools.prepareScreen(app, NexusAccessibilityService.instance, unlockPin = app.secure.getDeviceUnlockPin()) }
                app.agent.runRemote(prompt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AgentEngine.RemoteOutcome(false, "오류: ${e.message?.take(200)}")
            } finally {
                progressJob.cancel()
            }
            val end = System.currentTimeMillis()
            runCatching {
                db.collection("nexus_commands").document(id).set(
                    mapOf(
                        "status" to if (outcome.ok) "done" else "error",
                        "resultText" to outcome.text.take(4000),
                        "progress" to "",
                        "finishedAt" to end,
                    ),
                    SetOptions.merge(),
                ).await()
            }
            _incoming.value = null
        }
    }

    companion object {
        /** 1.0.65 — 구글 OAuth 제공자 ID · 계정 선택 프롬프트 파라미터 */
        const val GOOGLE_PROVIDER_ID = "google.com"
        const val GOOGLE_PROMPT_PARAM = "prompt"
        const val GOOGLE_SELECT_ACCOUNT = "select_account"

        /** 1.0.66 — 로그인/가입 직후 첫 클라우드 동기화를 기다리는 최대 시간 */
        const val INITIAL_SYNC_WAIT_MS = 15_000L

        /** 1.0.77 — 설정·API 키 변경 업로드 디바운스 (1.2초 → 250ms) */
        const val UPLOAD_DEBOUNCE_MS = 250L

        /** 1.0.113 — 로그아웃 전 로컬→클라우드 강제 백업 최대 대기 시간 */
        const val SIGNOUT_BACKUP_TIMEOUT_MS = 8_000L
        /** 1.0.120 — 원격 명령이 running 인 채 이 시간을 넘으면 실패 처리 (장시간 작업 대응 · 12시간) */
        const val REMOTE_RUNNING_TIMEOUT_MS = 12 * 60 * 60_000L

        /**
         * 1.0.65 — 구글 로그인에 붙는 추가 OAuth 파라미터.
         * selectAccount = true 면 `prompt=select_account` 로 계정 선택 화면을 강제해
         * 로그아웃 후 재로그인 때도 다른 계정을 고를 수 있다.
         */
        fun googleOAuthParams(selectAccount: Boolean = true): Map<String, String> =
            if (selectAccount) mapOf(GOOGLE_PROMPT_PARAM to GOOGLE_SELECT_ACCOUNT) else emptyMap()
    }
}
