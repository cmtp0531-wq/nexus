package com.nexus.agent.agent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.nexus.agent.ui.MainActivity

/**
 * 1.0.120 — 화면 조작(DEVICE) 작업 동안의 화면 유지 + 최저 밝기(배터리 절약) 안전장치.
 *
 *  사용자 요청:
 *   - "화면 조작 작업 중 화면 꺼짐 방지" → 작업 중 화면이 자동으로 꺼지거나 잠기지 않게
 *   - "잠금화면이면 잠금 풀고 연다음 화면 계속 키게하고 밝기 사용자가 사용안할때는 완전 최저로 하고 더 어둡게를 빨리"
 *
 *  합법적 범위:
 *   - PIN·패턴·지문 같은 잠금 화면 자동 해제는 안드로이드 보안상 불가하므로 절대 우회하지 않는다.
 *     (화면 깨우기·잠금화면 스와이프는 기존 [DeviceTools.prepareScreen] 범위 그대로)
 *   - 화면 켜짐 유지: MainActivity 창의 FLAG_KEEP_SCREEN_ON + PowerManager.SCREEN_DIM_WAKE_LOCK(안전 상한 12시간 · WAKE_LOCK 권한 확인)
 *   - 최저 밝기: 창 밝기 override 0.01f + (WRITE_SETTINGS 권한이 있으면) 시스템 밝기 최저 1 + OLED '더 어둡게' 접근성 오버레이(alpha 0.80, 터치 통과)
 *   - 해제: 작업 종료 · 정지 · 예외 · 취소 시 AgentEngine 의 finally 에서 [Lease.release] 가 반드시 불린다.
 *           두 번 불러도 안전하고, 중첩 작업은 참조 카운트로 마지막 하나가 끝날 때 한 번만 해제한다.
 */
object TaskScreenGuard {

    /** WakeLock 안전 상한 — 1.0.120 작업 시간 제한 제거로 장시간 작업도 끊기지 않게 12시간까지 유지한다 (작업 종료·정지·취소 시 finally 에서 즉시 해제) */
    const val MAX_TIMEOUT_MS = 12 * 60 * 60_000L
    /** 작업 중 최저 밝기 — 창 밝기 override (0.0 ~ 1.0) */
    const val DIM_BRIGHTNESS = 0.01f
    /** OLED '더 어둡게' 검은 막 투명도 — 0.80 이면 픽셀 발광이 크게 줄고 화면은 보인다 */
    const val DIM_OVERLAY_ALPHA = 0.80f
    /** WRITE_SETTINGS 권한이 있을 때 내리는 시스템 최저 밝기 값 (0 은 꺼짐이라 1) */
    const val SYSTEM_BRIGHTNESS_MIN = 1
    const val WAKE_LOCK_TAG = "NOX:deviceTaskScreenOn"

    /** 화면 꺼짐 방지를 걸어야 하는가 (화면 조작 DEVICE 작업 + 설정 켜짐 · 숨은 백그라운드 웹 작업은 제외) */
    fun shouldHoldScreenOn(enabled: Boolean, backgroundWeb: Boolean = false): Boolean = enabled && !backgroundWeb

    /** 작업 중 최저 밝기·더 어둡게를 걸어야 하는가 (화면 조작 DEVICE 작업 + 설정 켜짐 · 숨은 백그라운드 웹 작업은 제외) */
    fun shouldDimScreen(enabled: Boolean, backgroundWeb: Boolean = false): Boolean = enabled && !backgroundWeb

    /** finally 에서 반드시 부르는 해제 토큰 — 몇 번을 불러도 한 번만 해제한다 */
    class Lease internal constructor(private val onRelease: (() -> Unit)? = null) {
        @Volatile
        private var released = false
        val isReleased: Boolean get() = released

        @Synchronized
        fun release() {
            if (released) return
            released = true
            onRelease?.invoke()
        }
    }

    private var screenOnCount = 0
    private var dimCount = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var savedSysBrightness: Int? = null
    private var savedSysBrightnessMode: Int? = null

    /**
     * 작업 시작 시 한 번 호출하고, 돌려받은 [Lease] 를 finally 에서 release() 한다.
     *  - [keepScreenOn] = app.settings.keepScreenOnDuringTask
     *  - [dimScreen] = app.settings.dimScreenDuringTask
     */
    @Synchronized
    fun acquire(context: Context, keepScreenOn: Boolean, dimScreen: Boolean, backgroundWeb: Boolean = false): Lease {
        val appCtx = context.applicationContext ?: context
        val hold = shouldHoldScreenOn(keepScreenOn, backgroundWeb)
        val dim = shouldDimScreen(dimScreen, backgroundWeb)
        var screenRelease: (() -> Unit)? = null
        var dimRelease: (() -> Unit)? = null
        if (hold) {
            screenRelease = { releaseScreenOn(appCtx) }
            screenOnCount++
            if (screenOnCount == 1) startScreenOn(appCtx)
        }
        if (dim) {
            dimRelease = { releaseDim(appCtx) }
            dimCount++
            if (dimCount == 1) startDim(appCtx)
        }
        return Lease {
            screenRelease?.invoke()
            dimRelease?.invoke()
        }
    }

    @Suppress("DEPRECATION")
    private fun startScreenOn(appCtx: Context) {
        runCatching { MainActivity.current?.get()?.setKeepScreenOn(true) }
        runCatching {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@runCatching
            val granted = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.WAKE_LOCK) == PackageManager.PERMISSION_GRANTED
            if (!granted) return@runCatching
            val lock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, WAKE_LOCK_TAG)
            lock.setReferenceCounted(false)
            lock.acquire(MAX_TIMEOUT_MS)
            wakeLock = lock
        }
    }

    @Synchronized
    private fun releaseScreenOn(appCtx: Context) {
        if (screenOnCount <= 0) return
        screenOnCount--
        if (screenOnCount > 0) return
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
        runCatching { MainActivity.current?.get()?.setKeepScreenOn(false) }
    }

    @Suppress("DEPRECATION")
    private fun startDim(appCtx: Context) {
        runCatching { MainActivity.current?.get()?.setTaskDim(true) }
        // OLED 픽셀 발광을 줄이는 '더 어둡게' 막 — 접근성 오버레이 + FLAG_NOT_TOUCHABLE 이라 터치는 100% 통과
        runCatching { NexusAccessibilityService.instance?.showDimOverlay(DIM_OVERLAY_ALPHA) }
        // WRITE_SETTINGS 권한이 있는 경우에만 시스템 밝기도 최저로 — 권한이 없으면 크래시 없이 건너뛴다
        runCatching {
            if (!Settings.System.canWrite(appCtx)) return@runCatching
            val cr = appCtx.contentResolver
            if (savedSysBrightness == null) savedSysBrightness = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1)
            if (savedSysBrightnessMode == null) savedSysBrightnessMode = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, SYSTEM_BRIGHTNESS_MIN)
        }
    }

    @Synchronized
    private fun releaseDim(appCtx: Context) {
        if (dimCount <= 0) return
        dimCount--
        if (dimCount > 0) return
        runCatching { NexusAccessibilityService.instance?.hideDimOverlay() }
        runCatching { MainActivity.current?.get()?.setTaskDim(false) }
        runCatching {
            if (Settings.System.canWrite(appCtx)) {
                val cr = appCtx.contentResolver
                savedSysBrightnessMode?.let { Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, it) }
                savedSysBrightness?.takeIf { it >= 0 }?.let { Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, it) }
            }
        }
        savedSysBrightness = null
        savedSysBrightnessMode = null
    }
}
