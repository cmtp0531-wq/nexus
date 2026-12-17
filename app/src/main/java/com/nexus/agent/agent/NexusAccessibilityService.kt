package com.nexus.agent.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.nexus.agent.NexusApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * NEXUS 의 손과 눈.
 * 사용자가 설정 > 접근성 에서 직접 켜야 동작한다.
 * 화면 읽기, 누르기, 스크롤, 글자 입력, 제스처, 화면 캡처(API 30+)를 담당한다.
 */
class NexusAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NexusAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected
    }

    @Volatile
    var lastEventAt: Long = 0L
        private set

    lateinit var overlay: Overlay
        private set

    private var scope: CoroutineScope? = null
    private var lastShotAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        overlay = Overlay(this)
        val app = NexusApp.instance
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { sc ->
            sc.launch {
                combine(app.agent.state, app.settings.version) { s, _ -> s }.collect { s -> overlay.render(s) }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.packageName?.toString() == packageName) return
        lastEventAt = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (instance === this) instance = null
        _connected.value = false
        scope?.cancel(); scope = null
        if (::overlay.isInitialized) overlay.detach()
    }

    // ─────────── 화면 정보 ───────────

    @Suppress("DEPRECATION")
    fun screenSize(): Pair<Int, Int> {
        val dm = DisplayMetrics()
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        display.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    fun snapshot(): ScreenSnapshot {
        val (w, h) = screenSize()
        return ScreenReader.capture(windows ?: emptyList(), rootInActiveWindow, packageName, w, h)
    }

    /** 행동 뒤 화면 변화가 잠잠해질 때까지 기다린다. */
    suspend fun awaitIdle(minWaitMs: Long, quietMs: Long = 350, maxMs: Long = 3000) {
        val start = SystemClock.uptimeMillis()
        delay(minWaitMs)
        while (SystemClock.uptimeMillis() - start < maxMs) {
            val sinceEvent = SystemClock.uptimeMillis() - lastEventAt
            if (sinceEvent >= quietMs) return
            delay(100)
        }
    }

    // ─────────── 제스처 ───────────

    private suspend fun dispatch(g: GestureDescription): Boolean = overlay.hiddenWhile {
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val ok = dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }, null)
                if (!ok && cont.isActive) cont.resume(false)
            }
        }
    }

    suspend fun tap(x: Float, y: Float, durationMs: Long = 60): Boolean {
        val p = Path().apply { moveTo(x, y) }
        return dispatch(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, durationMs)).build())
    }

    suspend fun longPress(x: Float, y: Float): Boolean = tap(x, y, 800)

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350): Boolean {
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatch(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, durationMs.coerceIn(50, 3000))).build())
    }

    // ─────────── 화면 캡처 (비전 모델용) ───────────

    /** 화면을 찍어 긴 변이 [maxSide] 픽셀인 JPEG(Base64)로 돌려준다. 실패하면 null. */
    suspend fun screenshotJpegB64(maxSide: Int = 1280, quality: Int = 60): String? {
        // 시스템은 캡처 간격이 너무 짧으면 거부한다
        val gap = SystemClock.uptimeMillis() - lastShotAt
        if (gap < 400) delay(400 - gap)
        val bmp: Bitmap? = overlay.hiddenWhile {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    try {
                        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                            override fun onSuccess(result: ScreenshotResult) {
                                val out = try {
                                    val hb = result.hardwareBuffer
                                    val wrapped = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                                    val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    wrapped?.recycle()
                                    hb.close()
                                    soft
                                } catch (e: Exception) {
                                    null
                                }
                                if (cont.isActive) cont.resume(out)
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
        lastShotAt = SystemClock.uptimeMillis()
        bmp ?: return null
        return withContext(Dispatchers.Default) {
            val scale = maxSide.toFloat() / max(bmp.width, bmp.height)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
            val bos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, bos)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        }
    }
}
