package com.nexus.agent.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
import kotlin.math.abs
import kotlin.math.max

/**
 * NEXUS 의 손과 눈.
 * 사용자가 설정 > 접근성 에서 직접 켜야 동작한다.
 * 화면 읽기, 누르기, 스크롤, 글자 입력, 제스처, 화면 캡처(API 30+)를 담당한다.
 */
class NexusAccessibilityService : AccessibilityService() {

    companion object {
        /** 1.0.54 — 연속 캡처 최소 간격 (400ms → 180ms) */
        const val MIN_SHOT_GAP_MS = 180L

        /** 1.0.62 — Freefall 스타일 빠른 탭. 1.0.85 — 50ms → 75ms. 1.0.121 — 초고속 클릭 패치: 75ms → 20ms (dispatchGesture 안정 최소 범위 · long_click/swipe/drag 지속 시간은 그대로) */
        const val TAP_DURATION_MS = 20L
        /** 1.0.87 — 시선 클릭 완료 콜백 최후 안전 타임아웃 (이 시간이 지나면 무조건 완료로 처리) */
        const val GAZE_CLICK_TIMEOUT_MS = 350L
        /** 1.0.88 — 공중 손 제스처 드래그(시작점→끝점 끌기) 완료 콜백 최후 안전 타임아웃 */
        const val GAZE_DRAG_TIMEOUT_MS = 900L
        /** 1.0.94 — 공중 터치패드 연속 스크롤: 한 번의 스와이프 최소/최대 거리(화면 높이 비율) · 안전 타임아웃 */
        const val TOUCHPAD_MIN_STROKE_PX = 36f
        const val TOUCHPAD_MAX_STROKE_FRACTION = 0.42f
        const val TOUCHPAD_TIMEOUT_MS = 400L

        /** 1.0.62 — 길게 누르기 제스처 길이 (롱프레스 타임아웃보다 길게) */
        const val LONG_PRESS_DURATION_MS = 800L

        @Volatile
        var instance: NexusAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected

        /** 1.0.81 — 탭 직후 최소 안정화 대기 (180~240ms 범위) · 이벤트가 먼저 오면 잠잠해지는 대로 바로 진행 */
        const val TAP_SETTLE_MIN_MS = 200L
        const val TAP_SETTLE_QUIET_MS = 90L
        const val TAP_SETTLE_MAX_MS = 900L

        /** 1.0.85 — 이 길이 이상이거나 줄바꿈이 있는 글은 클립보드 붙여넣기(ACTION_PASTE)를 우선한다 */
        const val PASTE_MIN_CHARS = 40

        /** 1.0.125 — OCR 전용 원본 해상도 캡처 최소 간격 (저해상도 480px 스트림으로는 글자를 못 읽어 변화 프레임에서만 원본을 찍는다) */
        const val OCR_SHOT_MIN_INTERVAL_MS = 1_000L
    }

    @Volatile
    var lastEventAt: Long = 0L
        private set

    lateinit var overlay: Overlay
        private set

    private var scope: CoroutineScope? = null
    private var lastShotAt = 0L

    /** 1.0.125 — 마지막 OCR 전용 원본 캡처 시각 (스로틀 [OCR_SHOT_MIN_INTERVAL_MS]) */
    @Volatile
    private var lastOcrShotAt = 0L

    /** 1.0.62 — 클릭 통과 투명 표시 오버레이 (click/long_click/type/scroll 위치를 잠깐 보여 준다) */
    private var tapIndicator: TapIndicatorOverlay? = null

    /** 1.0.62 — 직전 캡처 이미지의 16×16 픽셀 그리드 (접근성 트리 무변화 때 픽셀 변화 보조 비교용) */
    @Volatile
    var lastShotGrid: IntArray? = null
        private set

    fun lastShotGridCopy(): IntArray? = lastShotGrid?.copyOf()

    /** 1.0.114 — 실시간 화면 변화 링 버퍼 (최근 200건 / 10초). onAccessibilityEvent 가 0ms 로 기록한다 */
    val screenJournal = ScreenEventJournal()

    /** 1.0.114 — 노드별 직전 상태 캐시 (checked/selected/enabled/text/desc) — false→true 같은 변화 diff 용도 (최대 400개 LRU) */
    private val nodeStates = object : LinkedHashMap<String, NodeState>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NodeState>?): Boolean = size > 400
    }

    private data class NodeState(
        val checked: Boolean,
        val selected: Boolean,
        val enabled: Boolean,
        val text: String,
        val desc: String,
    )

    /** 1.0.114 — 액션 시작 시각(업타임 ms). 이 시각 이후의 실시간 이벤트를 진전·요약에 쓴다 */
    fun journalMarkMs(): Long = SystemClock.uptimeMillis()

    /** 1.0.114 — sinceMs 이후의 실시간 화면 변화를 AI 프롬프트용 텍스트로 요약한다 (비전 불필요) */
    fun journalSince(sinceMs: Long): String = screenJournal.formatSince(sinceMs)

    /** 1.0.114 — sinceMs 이후 실제 진전(토스트·텍스트·체크/선택·클릭·스크롤·창 전환)이 있었는지 */
    fun hasJournalProgressSince(sinceMs: Long): Boolean = screenJournal.hasMeaningfulProgress(sinceMs)

    /** 화면 조작 위치 표시. 다른 앱 위에 표시 권한(Settings.canDrawOverlays)이 있을 때만 띄운다 */
    fun showTapIndicator(x: Float, y: Float, label: String, kind: String, bounds: Rect? = null) {
        if (!runCatching { android.provider.Settings.canDrawOverlays(this) }.getOrDefault(false)) return
        runCatching {
            val ind = tapIndicator ?: TapIndicatorOverlay(this).also { tapIndicator = it }
            ind.show(x, y, label, kind, bounds)
        }
    }

    private suspend fun hideTapIndicatorForCapture() {
        withContext(Dispatchers.Main) { runCatching { tapIndicator?.detach() } }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        overlay = Overlay(this)
        val app = NexusApp.instance
        // 접근성 서비스가 켜져 있는 동안에는 앱이 백그라운드여도 원격 명령 리스너가 살아 있게 한다
        runCatching { app.sync.ensureStarted() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + kotlinx.coroutines.CoroutineExceptionHandler { _, t: Throwable ->
            // 1.0.52 — 오버레이 표시 오류로 앱 전체가 종료되지 않게 한다
            runCatching { com.nexus.agent.data.CrashLog.write(filesDir, com.nexus.agent.data.CrashLog.format("overlay", t)) }
        }).also { sc ->
            sc.launch {
                combine(app.agent.state, app.settings.version) { s, _ -> s }.collect { s -> overlay.render(s) }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // 1.0.120 — 사용자가 화면을 직접 만지면 OLED '더 어둡게' 막을 즉시 걷는다 (터치는 막이 가로채지 않으므로 이벤트로 감지)
        if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START && dimOverlayView != null) {
            hideDimOverlay()
        }
        if (event.packageName?.toString() == packageName) return
        lastEventAt = SystemClock.uptimeMillis()
        // 1.0.114 — 이벤트를 버리지 않고 실시간으로 링 버퍼에 기록한다 (폴링 없음 · 전부 runCatching 으로 크래시 금지)
        runCatching { recordJournalEvent(event) }
    }

    // ─────────── 1.0.114 — 실시간 화면 변화 링 버퍼 기록 ───────────

    private fun recordJournalEvent(event: AccessibilityEvent) {
        val now = SystemClock.uptimeMillis()
        val pkg = event.packageName?.toString().orEmpty()
        val type = event.eventType
        val src = runCatching { event.source }.getOrNull()
        try {
            when (type) {
                AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> recordToastEvent(now, pkg, event)
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> recordWindowEvent(now, pkg, event, src)
                // 1.0.119 — 멀티 윈도우 팝업·키보드 창 변화도 즉시 기록 ([팝업]/[키보드] 섹션과 연동)
                AccessibilityEvent.TYPE_WINDOWS_CHANGED -> recordWindowsChangedEvent(now, pkg)
                AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ->
                    recordNodeEvent(now, pkg, event, src, ScreenEventJournal.Kind.CLICK)
                AccessibilityEvent.TYPE_VIEW_SELECTED ->
                    recordNodeEvent(now, pkg, event, src, ScreenEventJournal.Kind.SELECT)
                AccessibilityEvent.TYPE_VIEW_FOCUSED ->
                    recordNodeEvent(now, pkg, event, src, ScreenEventJournal.Kind.FOCUS)
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> recordTextEvent(now, pkg, event, src)
                AccessibilityEvent.TYPE_VIEW_SCROLLED -> recordScrollEvent(now, pkg, event, src)
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> recordContentEvent(now, pkg, event, src)
            }
        } catch (_: Throwable) {
            // 접근성 서비스는 어떤 경우에도 여기서 죽으면 안 된다
        } finally {
            recycleQuietly(src)
        }
    }

    /** 1.0.114 — API 33+ 는 recycle() 가 no-op 이고, 그 이하에서만 안전하게 반납한다 */
    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (android.os.Build.VERSION.SDK_INT < 33) {
            runCatching { @Suppress("DEPRECATION") node.recycle() }
        }
    }

    private fun cleanUiText(s: CharSequence?): String =
        s?.toString().orEmpty().replace(Regex("\\s+"), " ").trim()

    private fun eventTextOf(event: AccessibilityEvent): String =
        cleanUiText(event.text?.joinToString(" ") { it?.toString().orEmpty() }.orEmpty())

    private fun shortClassOf(cls: CharSequence?): String {
        val s = cls?.toString().orEmpty()
        val i = s.lastIndexOf('.')
        return (if (i >= 0) s.substring(i + 1) else s).take(32)
    }

    private fun clipUi(s: String, max: Int = 24): String =
        if (s.length > max) s.take((max - 1).coerceAtLeast(1)) + "…" else s

    private fun readNodeState(n: AccessibilityNodeInfo?): NodeState? {
        if (n == null) return null
        return runCatching {
            NodeState(
                checked = n.isChecked,
                selected = n.isSelected,
                enabled = n.isEnabled,
                text = cleanUiText(n.text),
                desc = cleanUiText(n.contentDescription),
            )
        }.getOrNull()
    }

    private fun nodeStateKey(pkg: String, n: AccessibilityNodeInfo?): String? {
        if (n == null) return null
        return runCatching {
            val id = n.viewIdResourceName.orEmpty()
            val cls = n.className?.toString().orEmpty()
            val r = Rect()
            n.getBoundsInScreen(r)
            "$pkg|$id|$cls|${r.left},${r.top},${r.right},${r.bottom}"
        }.getOrNull()
    }

    /** 직전 캐시 상태와 비교해 `false→true`, `"이전"→"이후"` 같은 diff 문자열을 만든다 */
    private fun diffNodeState(prev: NodeState?, cur: NodeState?): String {
        if (prev == null || cur == null) return ""
        val parts = ArrayList<String>(5)
        if (prev.checked != cur.checked) parts += "checked: ${prev.checked}→${cur.checked}"
        if (prev.selected != cur.selected) parts += "selected: ${prev.selected}→${cur.selected}"
        if (prev.enabled != cur.enabled) parts += "enabled: ${prev.enabled}→${cur.enabled}"
        if (prev.text != cur.text) parts += "text: \"${clipUi(prev.text)}\"→\"${clipUi(cur.text)}\""
        if (prev.desc != cur.desc) parts += "desc: \"${clipUi(prev.desc)}\"→\"${clipUi(cur.desc)}\""
        return parts.joinToString(", ")
    }

    private fun journalLabelOf(node: AccessibilityNodeInfo?, event: AccessibilityEvent?): String {
        val st = readNodeState(node)
        val fromNode = st?.let { if (it.text.isNotBlank()) it.text else it.desc }.orEmpty()
        if (fromNode.isNotBlank()) return fromNode
        val fromEvent = event?.let { eventTextOf(it) }.orEmpty()
        if (fromEvent.isNotBlank()) return fromEvent
        val cls = shortClassOf(node?.className ?: event?.className)
        return cls.ifBlank { "화면" }
    }

    private fun recordNodeEvent(
        now: Long,
        pkg: String,
        event: AccessibilityEvent,
        node: AccessibilityNodeInfo?,
        kind: ScreenEventJournal.Kind,
    ) {
        val cur = readNodeState(node)
        val key = nodeStateKey(pkg, node)
        val prev = if (key != null) nodeStates[key] else null
        var detail = diffNodeState(prev, cur)
        if (kind == ScreenEventJournal.Kind.SELECT && cur != null) {
            detail = when {
                prev != null && prev.selected != cur.selected -> "${prev.selected}→${cur.selected}"
                prev == null -> "selected→${cur.selected}"
                else -> detail
            }
        }
        val label = journalLabelOf(node, event)
        if (key != null && cur != null) nodeStates[key] = cur
        screenJournal.add(now, pkg, kind, label, detail)
    }

    private fun recordTextEvent(now: Long, pkg: String, event: AccessibilityEvent, node: AccessibilityNodeInfo?) {
        val cur = readNodeState(node)
        val key = nodeStateKey(pkg, node)
        val prev = if (key != null) nodeStates[key] else null
        val beforeEv = cleanUiText(event.beforeText)
        val afterEv = eventTextOf(event)
        val after = afterEv.ifBlank { cur?.text.orEmpty() }
        val before = when {
            beforeEv.isNotEmpty() -> beforeEv
            prev != null && prev.text != after -> prev.text
            else -> ""
        }
        val detail = if (before.isNotEmpty() || after.isNotEmpty()) {
            "text: \"${clipUi(before)}\"→\"${clipUi(after)}\""
        } else diffNodeState(prev, cur)
        val label = journalLabelOf(node, event)
        if (key != null) {
            nodeStates[key] = cur?.copy(text = after, desc = cur.desc.ifBlank { cleanUiText(node?.contentDescription) })
                ?: NodeState(false, false, true, after, "")
        }
        if (after.isNotBlank() || detail.isNotBlank()) {
            screenJournal.add(now, pkg, ScreenEventJournal.Kind.TEXT, label, detail)
        }
    }

    private fun recordScrollEvent(now: Long, pkg: String, event: AccessibilityEvent, node: AccessibilityNodeInfo?) {
        val label = journalLabelOf(node, event)
        val dx = runCatching { event.scrollDeltaX }.getOrDefault(0)
        val dy = runCatching { event.scrollDeltaY }.getOrDefault(0)
        val detail = if (dx != 0 || dy != 0) "dx=$dx, dy=$dy" else "스크롤 위치 변경"
        screenJournal.add(now, pkg, ScreenEventJournal.Kind.SCROLL, label, detail)
    }

    private fun recordWindowEvent(now: Long, pkg: String, event: AccessibilityEvent, node: AccessibilityNodeInfo?) {
        val cls = shortClassOf(event.className).ifBlank { shortClassOf(node?.className) }
        val texts = eventTextOf(event)
        val label = texts.ifBlank {
            cls.ifBlank { pkg.substringAfterLast('.').ifBlank { "화면" } }
        }
        val detail = if (cls.isNotBlank() && texts.isNotBlank()) cls else ""
        screenJournal.add(now, pkg, ScreenEventJournal.Kind.WINDOW, label, detail)
    }

    /** 1.0.119 — 창 목록 변화(팝업·메뉴·다이얼로그·키보드)를 실시간 일지에 남긴다 */
    private fun recordWindowsChangedEvent(now: Long, pkg: String) {
        val wins = runCatching { windows }.getOrNull() ?: return
        val kb = wins.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val popups = wins.count { w ->
            w.type == AccessibilityWindowInfo.TYPE_SYSTEM && (w.isActive || w.isFocused) ||
                (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && !w.isActive && !w.isFocused && w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD)
        }
        val detail = buildList {
            if (kb != null) add("키보드 열림")
            if (popups > 0) add("팝업/별도 창 ${popups}개")
        }.joinToString(" · ")
        if (detail.isNotBlank()) screenJournal.add(now, pkg, ScreenEventJournal.Kind.WINDOW, "창 변화", detail)
    }

    /** 토스트(android.widget.Toast)만 기록한다 — 일반 앱 알림 게시는 화면 변화가 아니라 거른다 */
    private fun recordToastEvent(now: Long, pkg: String, event: AccessibilityEvent) {
        val cls = event.className?.toString().orEmpty()
        val isToast = cls.contains("Toast", ignoreCase = true) || pkg == "android"
        if (!isToast) return
        val msg = eventTextOf(event)
        if (msg.isBlank()) return
        screenJournal.add(now, pkg, ScreenEventJournal.Kind.TOAST, msg, "")
    }

    /**
     * 1.0.114 — TYPE_WINDOW_CONTENT_CHANGED: 글자·설명·상태가 실제로 바뀐 노드만 경량으로 기록한다.
     * 시스템 UI(시계·배터리·배경 애니메이션)와 단순 서브트리/레이아웃 변화는 진전으로 과대 판정하지 않도록 버린다.
     */
    private fun recordContentEvent(now: Long, pkg: String, event: AccessibilityEvent, node: AccessibilityNodeInfo?) {
        if (pkg == "com.android.systemui") return
        val types = runCatching { event.contentChangeTypes }.getOrDefault(0)
        val meaningfulMask = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE
        if ((types and meaningfulMask) == 0) return
        val cur = readNodeState(node) ?: return
        val key = nodeStateKey(pkg, node) ?: return
        val prev = nodeStates[key]
        nodeStates[key] = cur
        val diff = diffNodeState(prev, cur)
        if (diff.isBlank()) return
        val kind = when {
            diff.contains("checked:") -> ScreenEventJournal.Kind.CHECK
            diff.contains("selected:") -> ScreenEventJournal.Kind.SELECT
            diff.contains("text:") -> ScreenEventJournal.Kind.TEXT
            else -> ScreenEventJournal.Kind.CONTENT
        }
        val detail = if (kind == ScreenEventJournal.Kind.SELECT) {
            Regex("selected: (true|false)→(true|false)").find(diff)
                ?.let { "${it.groupValues[1]}→${it.groupValues[2]}" } ?: diff
        } else diff
        screenJournal.add(now, pkg, kind, journalLabelOf(node, event), detail)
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
        // 1.0.120 — 서비스가 꺼질 때 '더 어둡게' 막이 화면에 남아 먹통이 되지 않게 반드시 걷는다
        hideDimOverlay()
        if (instance === this) instance = null
        _connected.value = false
        scope?.cancel(); scope = null
        if (::overlay.isInitialized) overlay.detach()
        tapIndicator?.detach(); tapIndicator = null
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

    /**
     * 1.0.120 — 지금 화면(활성 창)의 포그라운드 패키지. open_app 이 이미 열려 있는 앱을 다시 여는지 판별하는 데 쓴다.
     *  - 활성 창 루트의 packageName 우선, 비어 있으면 활성/포커스된 애플리케이션 창의 루트 packageName.
     */
    fun currentForegroundPackage(): String {
        val active = runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
        if (active.isNotBlank()) return active
        return runCatching {
            (windows ?: emptyList())
                .sortedByDescending { runCatching { it.layer }.getOrDefault(0) }
                .firstOrNull { w ->
                    runCatching { w.type }.getOrDefault(-1) == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        runCatching { w.isActive || w.isFocused }.getOrDefault(false)
                }
                ?.let { w -> runCatching { w.root?.packageName?.toString().orEmpty() }.getOrDefault("") }
                .orEmpty()
        }.getOrDefault("")
    }

    // ─────────── 1.0.120 — OLED '더 어둡게' 오버레이 (작업 중 최저 밝기) ───────────

    /** 1.0.120 — 지금 떠 있는 '더 어둡게' 검은 막 뷰 (없으면 null) */
    @Volatile
    private var dimOverlayView: View? = null

    /**
     * 1.0.120 — 일반 앱이 켤 수 없는 시스템 '더 어둡게'(WRITE_SECURE_SETTINGS 필요) 대신,
     * 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)로 검은 반투명 막을 0.01초 만에 얹어 OLED 픽셀 발광을 줄인다.
     *  - FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN → 터치·제스처를 100% 그대로 통과시킨다.
     *  - 작업이 끝나거나 정지·취소(finally) 또는 사용자가 화면을 만지면 [hideDimOverlay] 로 즉시 제거한다.
     */
    @Suppress("DEPRECATION")
    fun showDimOverlay(alpha: Float = TaskScreenGuard.DIM_OVERLAY_ALPHA) {
        // 1.0.120 — WindowManager 조작은 반드시 메인 스레드에서 (AgentEngine 코루틴 스레드에서 불려도 안전하게)
        Handler(Looper.getMainLooper()).post {
            if (dimOverlayView != null) return@post
            runCatching {
                val wm = getSystemService(WindowManager::class.java) ?: return@post
                val v = View(this)
                v.setBackgroundColor(Color.BLACK)
                v.alpha = alpha.coerceIn(0f, 1f)
                val p = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                )
                wm.addView(v, p)
                dimOverlayView = v
            }
        }
    }

    /** 1.0.120 — '더 어둡게' 막을 즉시 제거한다 (두 번 불러도 안전 · 메인 스레드로) */
    fun hideDimOverlay() {
        Handler(Looper.getMainLooper()).post {
            val v = dimOverlayView ?: return@post
            dimOverlayView = null
            runCatching { getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
        }
    }

    /** 행동 뒤 화면 변화가 잠잠해질 때까지 기다린다. */
    suspend fun awaitIdle(minWaitMs: Long, quietMs: Long = 160, maxMs: Long = 1500) {
        val start = SystemClock.uptimeMillis()
        delay(minWaitMs)
        while (SystemClock.uptimeMillis() - start < maxMs) {
            val sinceEvent = SystemClock.uptimeMillis() - lastEventAt
            if (sinceEvent >= quietMs) return
            delay(40)
        }
    }

    /**
     * 1.0.81 — 탭 직후 최소 안정화 대기.
     * 애니메이션·렌더링이 시작되기도 전에 바로 스냅샷을 떠 "화면 변화 없음"으로 오판하지 않도록
     * 최소 [minMs](180~240ms) 를 기다린다. 단 탭 이후 접근성 창·콘텐츠 변경 이벤트가 먼저 들어오면
     * (화면이 실제로 반응했다는 뜻) 그 이벤트가 잠잠해지면 바로 진행한다.
     */
    suspend fun awaitTapSettle(minMs: Long = TAP_SETTLE_MIN_MS, quietMs: Long = TAP_SETTLE_QUIET_MS, maxMs: Long = TAP_SETTLE_MAX_MS) {
        val start = SystemClock.uptimeMillis()
        val eventMark = lastEventAt
        while (SystemClock.uptimeMillis() - start < minMs) {
            // 이벤트가 먼저 오면 최소 대기를 다 채우지 않고 잠잠해지는 대로 진행한다
            if (lastEventAt > eventMark) {
                val since = SystemClock.uptimeMillis() - lastEventAt
                if (since >= quietMs) return
            }
            delay(25)
        }
        while (SystemClock.uptimeMillis() - start < maxMs) {
            val since = SystemClock.uptimeMillis() - lastEventAt
            if (since >= quietMs) return
            delay(30)
        }
    }

    // ─────────── 글자 입력 (SET_TEXT → 클립보드 붙여넣기 폴백) ───────────

    private fun nodeText(n: AccessibilityNodeInfo?): String = runCatching { n?.text?.toString() }.getOrNull().orEmpty()

    /** 노드의 속성을 새로고침해서 최신 글자를 읽는다 (ACTION_SET_TEXT 뒤 검증용) */
    @Suppress("DEPRECATION")
    private fun freshText(n: AccessibilityNodeInfo?): String {
        if (n == null) return ""
        runCatching { n.refresh() }
        return nodeText(n)
    }

    private fun sameField(a: AccessibilityNodeInfo?, b: AccessibilityNodeInfo?): Boolean {
        if (a == null || b == null) return false
        val ra = Rect(); runCatching { a.getBoundsInScreen(ra) }
        val rb = Rect(); runCatching { b.getBoundsInScreen(rb) }
        return ra == rb && runCatching { a.viewIdResourceName == b.viewIdResourceName }.getOrDefault(false)
    }

    private fun probeOf(text: String): String = text.filter { !it.isWhitespace() }.take(12)

    /** ACTION_SET_TEXT 가 true 를 돌려줘도 실제 노드 글자에 반영되지 않는 경우(WebView·리치 에디터)를 걸러낸다 */
    private fun textReflected(node: AccessibilityNodeInfo, text: String, append: Boolean): Boolean {
        if (text.isBlank()) return true
        val probe = probeOf(text)
        if (probe.isEmpty()) return true
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        return listOf(node, focused).filterNotNull().any { n ->
            freshText(n).filter { !it.isWhitespace() }.contains(probe)
        }
    }

    private fun selectRange(node: AccessibilityNodeInfo, start: Int, end: Int) {
        val b = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b) }
    }

    private fun setNodeText(node: AccessibilityNodeInfo, value: String): Boolean = runCatching {
        val b = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
    }.getOrDefault(false)

    private fun restoreClipboard(cm: ClipboardManager, old: ClipData?) {
        if (old == null) return
        runCatching { cm.setPrimaryClip(old) }
    }

    /**
     * 글자를 입력한다. Google Docs·Notion·WebView·커스텀 에디터처럼 ACTION_SET_TEXT 를 무시하는 곳을 위해
     *   1) 요소가 있으면 실제 좌표 터치 + ACTION_FOCUS 로 커서 포커스를 확실히 잡고
     *   2) ACTION_SET_TEXT 를 시도하되, false 를 반환하거나 true 여도 실제 글자에 반영되지 않으면
     *   3) 클립보드에 넣고 ACTION_PASTE 로 붙여넣는 폴백을 자동으로 실행한다.
     * [submit] 이 true 면 ACTION_IME_ENTER 로 제출하고, 실패하면 화면의 검색·전송 버튼을 누른다.
     * 1.0.85 — 긴 글·문서(40자 이상 또는 줄바꿈 포함)나 [pasteFirst]=true(붙여넣기 도구)는 한 글자씩 넣지 않고
     *   **클립보드에 넣고 ACTION_PASTE 로 한 번에 붙여넣기**를 먼저 시도한다 (구글 독스·노션·메모·메일 대응).
     */
    suspend fun smartType(el: UiElement?, text: String, append: Boolean, submit: Boolean, vaultSecret: Boolean = false, pasteFirst: Boolean = false): Pair<Boolean, String> {
        var target: AccessibilityNodeInfo = el?.node
            ?: runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: return false to "글을 넣을 입력창을 찾지 못함. 먼저 입력창을 눌러라."
        // 1.0.128 — Glide 커서: 긴 글·문서는 붙여넣기(paste_text → I-빔 + 붙여넣기 배지), 짧은 입력은 type(I-빔 + 입력 배지)
        val preferPaste = pasteFirst || text.length >= PASTE_MIN_CHARS || text.contains('\n')
        val indicatorKind = if (preferPaste) "paste_text" else "type"
        el?.let { showTapIndicator(it.bounds.exactCenterX(), it.bounds.exactCenterY(), it.text.ifBlank { "입력" }.take(15), indicatorKind, it.bounds) }
            ?: runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.let { f ->
                val r = Rect(); f.getBoundsInScreen(r)
                if (r.width() > 2 && r.height() > 2) showTapIndicator(r.exactCenterX(), r.exactCenterY(), "입력", indicatorKind, r)
            }
        // 1.0.37 — 비밀번호 입력창에는 금고(VaultStore)에서 내부 복호화한 값(vaultSecret=true)만 넣는다.
        // 평문으로 비밀번호를 넣으려는 호출은 그대로 차단한다.
        if (el?.password == true || runCatching { target.isPassword }.getOrDefault(false)) {
            if (!vaultSecret) return false to "비밀번호 입력창에는 입력하지 않는다. 사용자에게 직접 입력하도록 안내하라."
        }

        // 1) 포커스 확보
        if (el != null) {
            val cur = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            val already = sameField(cur, target) && runCatching { cur?.isFocused == true }.getOrDefault(false)
            runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
            if (!already) {
                val tapped = runCatching { tap(el.bounds.exactCenterX(), el.bounds.exactCenterY()) }.getOrDefault(false)
                if (!tapped) runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                // 1.0.62 — 포커스 정착 대기 단축 (180/120ms → 100/80ms)
                delay(if (tapped) 100 else 80)
                val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                if (focused != null) target = focused
                else if (runCatching { el.node.isEditable }.getOrDefault(false)) target = el.node
            }
        }

        // 2) ACTION_SET_TEXT 시도 + 실제 반영 검증
        // 1.0.85 — 긴 글·문서 입력은 처음부터 클립보드 + ACTION_PASTE 로 한 번에 붙여넣는다
        val before = freshText(target)
        val full = if (append) before + text else text
        val setRet = if (preferPaste) false else setNodeText(target, full)
        var ok = !preferPaste && setRet && textReflected(target, text, append)
        var how = "입력함"

        // 3) 실패(또는 반영 안 됨) → 클립보드 붙여넣기 폴백
        if (!ok) {
            val cm = runCatching { getSystemService(ClipboardManager::class.java) }.getOrNull()
            val old = runCatching { cm?.primaryClip }.getOrNull()
            val clipOk = cm != null && runCatching { cm.setPrimaryClip(ClipData.newPlainText("nexus", full)) }.isSuccess
            if (clipOk) {
                if (!append) {
                    // 기존 글이 있는 일반 입력창이면 비우거나 전체 선택(붙여넣기가 선택 영역을 대체)
                    val existing = freshText(target)
                    if (existing.isNotEmpty()) {
                        val cleared = setNodeText(target, "")
                        val afterClear = freshText(target)
                        if (!cleared || afterClear.isNotEmpty()) {
                            val len = afterClear.length.coerceAtLeast(existing.length)
                            selectRange(target, 0, len)
                        }
                    }
                } else {
                    val existing = freshText(target)
                    if (existing.isNotEmpty()) selectRange(target, existing.length, existing.length)
                }
                var pasteNode = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: target
                var pasted = runCatching { pasteNode.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
                if (!pasted && pasteNode !== target) {
                    pasted = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
                }
                if (pasted) {
                    delay(280)
                    ok = true
                    how = "붙여넣기로 입력함"
                }
                restoreClipboard(cm!!, old)
            }
        }

        // 3b) 1.0.85 — 붙여넣기도 실패했으면 마지막으로 ACTION_SET_TEXT 를 시도한다
        if (!ok && preferPaste) {
            val retry = setNodeText(target, full)
            if (retry && textReflected(target, text, append)) {
                ok = true
                how = "입력함"
            }
        }

        // 4) 제출 (엔터 → 실패 시 검색·전송 버튼)
        var msg = when {
            // 1.0.37 — 금고 값은 실제 비밀번호를 돌려주지 않고 •••• 로만 기록한다
            ok -> "$how: \"" + (if (vaultSecret) ScreenReader.PASSWORD_MASK else text.take(60)) + "\""
            else -> "입력 실패 (이 입력창은 직접 입력을 막을 수 있음)"
        }
        if (ok && submit) {
            val sent = submitEnter(target)
            msg += if (sent) " · 엔터(제출)함" else " · 엔터 실패 (검색/전송 버튼을 눌러라)"
        }
        return ok to msg
    }

    /** 1.0.54 — 계획의 key{"enter"} 명령: 지금 포커스된 입력창에 엔터(제출)를 보낸다 */
    suspend fun pressEnter(): Boolean {
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return false
        return submitEnter(focused)
    }

    /** IME 엔터(ACTION_IME_ENTER)로 제출한다. 앱이 무시하면 화면의 검색·전송 버튼을 누른다. */
    private suspend fun submitEnter(target: AccessibilityNodeInfo): Boolean {
        val imeEnter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val n = focused ?: target
        if (runCatching { n.performAction(imeEnter) }.getOrDefault(false)) return true
        if (n !== target && runCatching { target.performAction(imeEnter) }.getOrDefault(false)) return true
        delay(120)
        if (runCatching { n.performAction(imeEnter) }.getOrDefault(false)) return true
        val snapNow = runCatching { snapshot() }.getOrNull() ?: return false
        val words = listOf("검색", "search", "전송", "send", "보내기", "엔터", "enter", "이동", "go")
        val btn = snapNow.elements.firstOrNull { e ->
            if (!e.clickable || e.editable || e.text.isBlank()) return@firstOrNull false
            val label = e.text.trim().lowercase()
            words.any { w -> label == w || label.contains(w) }
        } ?: return false
        if (runCatching { btn.node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
        return runCatching { tap(btn.bounds.exactCenterX(), btn.bounds.exactCenterY()) }.getOrDefault(false)
    }

    // ─────────── 제스처 ───────────

    /**
     * 1.0.85 — 제스처·화면 캡처 동안 NOX 오버레이(Overlay + 상단 배지/앱 모양 플로팅 버튼)를 모두 잠시 숨긴다.
     *  FloatingVoiceOverlay 창이 상단(뒤로가기·내보내기·1080p)이나 가장자리 버튼 터치를 가로채 dispatchGesture 가 씹히는 문제를 막는다.
     */
    private suspend fun <T> withOverlaysHidden(block: suspend () -> T): T {
        com.nexus.agent.voice.FloatingVoiceOverlay.setGestureHidden(true)
        try {
            return overlay.hiddenWhile { block() }
        } finally {
            com.nexus.agent.voice.FloatingVoiceOverlay.setGestureHidden(false)
        }
    }

    private suspend fun dispatch(g: GestureDescription): Boolean = withOverlaysHidden {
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

    /**
     * 1.0.85 — 손가락 터치: 좌표를 화면 안(1..screenW-1, 1..screenH-1)으로 안전하게 클램프한 뒤 탭 제스처를 보낸다.
     * 화면 밖 좌표나 가장자리(0, width) 좌표로 제스처가 취소되는 것을 막는다.
     */
    suspend fun tap(x: Float, y: Float, durationMs: Long = TAP_DURATION_MS): Boolean {
        val (w, h) = screenSize()
        val cx = x.coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())
        val cy = y.coerceIn(1f, (h - 1).coerceAtLeast(1).toFloat())
        val p = Path().apply { moveTo(cx, cy) }
        return dispatch(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, durationMs)).build())
    }

    /**
     * 1.0.85 — 시선 마우스 클릭: 좌표를 클램프해 dispatchGesture 로 탭하고 완료되면 [onDone] 을 부른다.
     * 호출 스레드와 무관하게 메인 스레드에서 실행한다.
     * 1.0.87 — 콜백이 오지 않거나 제스처가 지연돼도 최대 [GAZE_CLICK_TIMEOUT_MS] 뒤 무조건 onDone(false) 로
     * 끝내 오버레이·제스처 숨김이 잡히는 일을 막는다.
     */
    fun performGazeClick(x: Float, y: Float, onDone: (Boolean) -> Unit = {}) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val (w, h) = screenSize()
            val cx = x.coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())
            val cy = y.coerceIn(1f, (h - 1).coerceAtLeast(1).toFloat())
            val p = Path().apply { moveTo(cx, cy) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, TAP_DURATION_MS)).build()
            var done = false
            fun finish(ok: Boolean) {
                if (done) return
                done = true
                onDone(ok)
            }
            // 1.0.87 — 최후 안전 타임아웃: 콜백이 영영 오지 않아도 완료 처리
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ finish(false) }, GAZE_CLICK_TIMEOUT_MS)
            runCatching {
                dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
                    override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
                }, null)
            }.onFailure { finish(false) }
        }
    }

    /**
     * 1.0.88 — 공중 손 제스처 드래그: 시작점에서 끝점까지 누른 채 끄는 한 번의 스트로크 제스처.
     * 좌표를 화면 안으로 클램프하고, 완료·취소·타임아웃 중 먼저 오는 것으로 [onDone] 을 한 번만 부른다.
     */
    fun performGazeDrag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 260L, onDone: (Boolean) -> Unit = {}) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val (w, h) = screenSize()
            val sx = x1.coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())
            val sy = y1.coerceIn(1f, (h - 1).coerceAtLeast(1).toFloat())
            val ex = x2.coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())
            val ey = y2.coerceIn(1f, (h - 1).coerceAtLeast(1).toFloat())
            val p = Path().apply { moveTo(sx, sy); lineTo(ex, ey) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, durationMs.coerceIn(50, 3000))).build()
            var done = false
            fun finish(ok: Boolean) {
                if (done) return
                done = true
                onDone(ok)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ finish(false) }, GAZE_DRAG_TIMEOUT_MS)
            runCatching {
                dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
                    override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
                }, null)
            }.onFailure { finish(false) }
        }
    }

    /**
     * 1.0.94 — 공중 터치패드 연속 스크롤: 손가락 이동 거리에 비례한 [dyPx](px · + = 아래로/다음 내용 · - = 위로)만큼
     * 짧은 세로 스와이프를 dispatchGesture 로 보낸다. 호출할 때마다 (~100ms 간격) 이어 보내면 손가락을 움직인 만큼만
     * 부드럽게 연속 스크롤된다. 스와이프 길이는 화면 높이의 42% 로 제한하고 지속 시간은 70~115ms 로 짧게 유지해
     * 다음 스크롤 스텝과 자연스럽게 이어진다. 완료·취소·타임아웃 중 먼저 오는 것으로 [onDone] 을 한 번만 부른다.
     */
    fun performTouchpadScroll(x: Float, y: Float, dyPx: Float, onDone: (Boolean) -> Unit = {}) {
        if (!dyPx.isFinite() || abs(dyPx) < 0.5f) {
            onDone(false)
            return
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val (w, h) = screenSize()
            val cx = x.coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())
            val cy = y.coerceIn(1f, (h - 1).coerceAtLeast(1).toFloat())
            val maxStroke = (h * TOUCHPAD_MAX_STROKE_FRACTION).coerceAtLeast(TOUCHPAD_MIN_STROKE_PX)
            val dist = abs(dyPx).coerceIn(TOUCHPAD_MIN_STROKE_PX, maxStroke)
            // dyPx > 0(아래 내용) → 손가락을 아래→위로 쓸기 (startY > endY)
            val dir = if (dyPx > 0f) 1f else -1f
            val half = dist * 0.5f
            val maxCenter = (h - 4f - half).coerceAtLeast(4f + half)
            val centerY = cy.coerceIn(4f + half, maxCenter)
            val startY = centerY + dir * half
            val endY = centerY - dir * half
            val duration = (70f + dist * 0.08f).toLong().coerceIn(70L, 115L)
            val p = Path().apply { moveTo(cx, startY); lineTo(cx, endY) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, duration)).build()
            var done = false
            fun finish(ok: Boolean) {
                if (done) return
                done = true
                onDone(ok)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ finish(false) }, TOUCHPAD_TIMEOUT_MS)
            runCatching {
                dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
                    override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
                }, null)
            }.onFailure { finish(false) }
        }
    }

    /**
     * 1.0.85 — 시선 마우스 자석 스냅용: 현재 접근성 트리에서 클릭 가능한 노드(isClickable)의 화면 bounds 를 모은다.
     * (작은 아이콘은 시선을 가져가면 반경 GazeSnap.DEFAULT_RADIUS_DP 안에서 중심으로 당겨진다)
     */
    fun clickableRects(): List<Rect> {
        val out = mutableListOf<Rect>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 30 || out.size >= 80) return
            if (!runCatching { n.isVisibleToUser }.getOrDefault(false)) return
            if (n.isClickable || n.isLongClickable) {
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.width() > 1 && r.height() > 1) out += r
            }
            val cnt = runCatching { n.childCount }.getOrDefault(0)
            for (i in 0 until cnt) {
                val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                walk(c, depth + 1)
                if (out.size >= 80) return
            }
        }
        runCatching {
            val roots = mutableListOf<AccessibilityNodeInfo>()
            rootInActiveWindow?.let { roots += it }
            runCatching { windows }.getOrNull()?.forEach { w ->
                if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                    runCatching { w.root }.getOrNull()?.let { it2 -> if (roots.none { r -> r === it2 }) roots += it2 }
                }
            }
            roots.forEach { walk(it, 0) }
        }
        return out
    }

    suspend fun longPress(x: Float, y: Float): Boolean = tap(x, y, LONG_PRESS_DURATION_MS)

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350): Boolean {
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatch(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, durationMs.coerceIn(50, 3000))).build())
    }

    /**
     * 잠금 화면이 떠 있으면 화면 중앙 하단 → 상단으로 한 번 밀어 올린다.
     * 사용자에게 잠금을 풀어 달라고 묻지 않고, 할 수 있는 만큼만 조용히 시도한다.
     */
    suspend fun unlockSwipeOnce(): Boolean {
        val (w, h) = screenSize()
        return swipe(w * 0.5f, h * 0.82f, w * 0.5f, h * 0.27f, 300)
    }

    // ─────────── 1.0.78 — 잠금화면 PIN/비밀번호 자동 입력 ───────────

    /** 트리 전체 노드를 깊이 우선으로 모은다 (잠금화면 키패드는 루트 아래 여러 컨테이너에 흩어져 있다) */
    private fun collectAllNodes(root: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (root == null || depth > 30 || out.size > 400) return
        out += root
        for (i in 0 until root.childCount) {
            val c = runCatching { root.getChild(i) }.getOrNull() ?: continue
            collectAllNodes(c, out, depth + 1)
        }
    }

    private fun nodeLabel(n: AccessibilityNodeInfo): String =
        ((runCatching { n.text?.toString() }.getOrNull().orEmpty()) + " " +
            (runCatching { n.contentDescription?.toString() }.getOrNull().orEmpty())).trim()

    private suspend fun clickLockNode(n: AccessibilityNodeInfo): Boolean {
        if (runCatching { n.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
        val r = Rect()
        runCatching { n.getBoundsInScreen(r) }
        if (r.width() <= 0 || r.height() <= 0) return false
        return tap(r.exactCenterX(), r.exactCenterY())
    }

    private fun findConfirmButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val okWords = listOf("확인", "OK", "ok", "Enter", "enter", "엔터", "완료", "Done", "done", "잠금해제", "Unlock", "unlock", "다음", "Next")
        return nodes.firstOrNull { n ->
            val label = nodeLabel(n)
            label.isNotBlank() && okWords.any { label == it || label.contains(it) }
        }
    }

    /**
     * 1.0.78 — 다른 기기에서 원격 조작할 때 잠금화면의 PIN/비밀번호를 자동으로 입력한다.
     *  1) 비밀번호 입력창(EditText · isEditable)이 있으면 포커스 후 ACTION_SET_TEXT + 엔터(확인 버튼 폴백)
     *  2) 숫자 키패드 버튼(contentDescription 또는 text 가 각 자리 숫자인 노드)을 차례로 누른 뒤 확인/OK/Enter 버튼을 누른다
     * 하나라도 실제로 입력했으면 true.
     */
    suspend fun enterPinOrPassword(pin: String): Boolean {
        val p = pin.trim()
        if (p.isEmpty()) return false
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { rootInActiveWindow }.getOrNull()?.let { roots += it }
        runCatching { windows }.getOrNull()?.forEach { w -> runCatching { w.root }.getOrNull()?.let { roots += it } }
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val seen = mutableSetOf<Int>()
        roots.forEach { r -> if (seen.add(System.identityHashCode(r))) collectAllNodes(r, nodes) }
        if (nodes.isEmpty()) return false

        // 1) 비밀번호 입력창(EditText · isEditable)이 있으면 먼저 그쪽에 넣는다
        val edit = nodes.firstOrNull { n ->
            runCatching { n.isEditable || n.isPassword || n.className?.toString()?.contains("EditText", true) == true }.getOrDefault(false)
        }
        if (edit != null) {
            runCatching { edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
            if (setNodeText(edit, p)) {
                delay(80)
                if (!submitEnter(edit)) findConfirmButton(nodes)?.let { clickLockNode(it) }
                return true
            }
        }

        // 2) 숫자 키패드 버튼을 자리마다 차례로 누른다
        val digits = p.filter { it.isDigit() }
        if (digits.isNotEmpty()) {
            val used = mutableSetOf<Int>()
            var clicked = 0
            for (ch in digits) {
                val target = nodes.firstOrNull { n ->
                    val id = System.identityHashCode(n)
                    if (id in used) return@firstOrNull false
                    val label = nodeLabel(n)
                    label == ch.toString() || label == "숫자 $ch" || label == "number $ch"
                }
                if (target != null) {
                    used += System.identityHashCode(target)
                    if (clickLockNode(target)) clicked++
                    delay(70)
                }
            }
            if (clicked > 0) {
                delay(120)
                findConfirmButton(nodes)?.let { clickLockNode(it) }
                return true
            }
        }
        return false
    }

    // ─────────── 화면 캡처 (비전 모델용 · Set-of-Mark 번호 박스) ───────────

    /**
     * 화면을 찍어 긴 변이 [maxSide] 픽셀인 JPEG(Base64)로 돌려준다. 실패하면 null.
     * [elements] 를 주면 클릭·입력·스크롤 가능한 요소의 bounds 위에 얇은 테두리와 [번호] 배지를
     * 직접 그려서 보낸다 (Set-of-Mark — 텍스트 목록의 [번호] 와 같은 번호).
     */
    suspend fun screenshotJpegB64(
        maxSide: Int = 1280,
        quality: Int = 70,
        elements: List<UiElement> = emptyList(),
    ): String? {
        // 1.0.54 — 시스템 캡처 간격 제한은 유지하되 스텝 지연을 줄이기 위해 최소 간격을 400ms → 180ms 로 단축
        hideTapIndicatorForCapture()
        val gap = SystemClock.uptimeMillis() - lastShotAt
        if (gap < MIN_SHOT_GAP_MS) delay(MIN_SHOT_GAP_MS - gap)
        val bmp: Bitmap? = withOverlaysHidden {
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
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
            val out: Bitmap = if (elements.isNotEmpty()) {
                val marked = scaled.copy(Bitmap.Config.ARGB_8888, true)
                if (marked != null) {
                    runCatching { drawSetOfMark(marked, elements, screenSize()) }
                    if (scaled !== bmp) scaled.recycle()
                    marked
                } else scaled
            } else scaled
            val bos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
            // 1.0.62 — Set-of-Mark 를 그리기 전 원본 화면을 16×16 그리드로 요약해 둔다 (픽셀 변화 보조 감지용)
            gridOf(bmp)?.let { lastShotGrid = it }
            if (out !== bmp) out.recycle()
            if (scaled !== bmp && scaled !== out) scaled.recycle()
            bmp.recycle()
            Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        }
    }

    /** 원본 화면을 16×16 셀 평균 RGB 그리드로 요약한다 (실패하면 null) */
    private fun gridOf(bmp: Bitmap): IntArray? = runCatching {
        val g = PixelChange.GRID
        val tiny = Bitmap.createScaledBitmap(bmp, g, g, true) ?: return null
        val px = IntArray(g * g)
        tiny.getPixels(px, 0, g, 0, 0, g, g)
        if (tiny !== bmp) tiny.recycle()
        PixelChange.gridFromArgb(px, g, g, g)
    }.getOrNull()

    /**
     * 1.0.62 — 지금 화면을 찍어 아주 작은 16×16 픽셀 그리드만 돌려준다 (JPEG 인코딩 없음).
     * 접근성 트리 signature 가 그대로일 때 픽셀 변화를 보조로 확인하는 용도라 가볍게 동작한다.
     */
    suspend fun thumbnailGrid(): IntArray? {
        hideTapIndicatorForCapture()
        val gap = SystemClock.uptimeMillis() - lastShotAt
        if (gap < MIN_SHOT_GAP_MS) delay(MIN_SHOT_GAP_MS - gap)
        val bmp: Bitmap? = withOverlaysHidden {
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
            val grid = gridOf(bmp)
            bmp.recycle()
            if (grid != null) lastShotGrid = grid
            grid
        }
    }

    /**
     * 1.0.125 — OCR 전용 원본 해상도 화면 캡처 (스로봤 [OCR_SHOT_MIN_INTERVAL_MS]).
     *  - ScreenCaptureStream 이 480px 저해상도로만 캐처하기(전체 렉 박멸) 때문에 글자 OCR 품질이 떨어져,
     *    화면이 바뀜 프레임에서만 접근성 takeScreenshot() 으로 원본을 한 장 찍어 OCR 엔짙에 넘긴다.
     *  - 스로봤 안이거나 실패하면 null — 스트림은 OCR 없이 기록만 한다.
     *  - 성공 시 ARGB_8888 소프트 비트맵(호출자가 recycle) 을 돌려준다.
     */
    suspend fun screenshotBitmapForOcr(): Bitmap? {
        val now = SystemClock.uptimeMillis()
        if (now - lastOcrShotAt < OCR_SHOT_MIN_INTERVAL_MS) return null
        lastOcrShotAt = now
        return withContext(Dispatchers.Main) {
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

    /** 클릭·입력·스크롤 요소 위에 얇은 테두리와 [번호] 배지를 그린다 (Set-of-Mark) */
    private fun drawSetOfMark(bitmap: Bitmap, elements: List<UiElement>, screen: Pair<Int, Int>) {
        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val sw = screen.first.coerceAtLeast(1)
        val sh = screen.second.coerceAtLeast(1)
        val kx = w / sw
        val ky = h / sh
        val accent = Color.rgb(86, 224, 255)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (w * 0.0024f).coerceAtLeast(2f)
            color = accent
            alpha = 215
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accent
            alpha = 240
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(5, 12, 20)
            textSize = (w * 0.017f).coerceAtLeast(12f)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        val box = RectF()
        var drawn = 0
        for (e in elements) {
            if (!(e.clickable || e.editable || e.scrollable)) continue
            if (drawn >= 70) break
            val l = (e.bounds.left * kx).coerceIn(0f, w)
            val t = (e.bounds.top * ky).coerceIn(0f, h)
            val r = (e.bounds.right * kx).coerceIn(0f, w)
            val b = (e.bounds.bottom * ky).coerceIn(0f, h)
            if (r - l < 2f || b - t < 2f) continue
            box.set(l, t, r, b)
            val rad = minOf(box.width(), box.height()).coerceAtMost(w * 0.012f)
            canvas.drawRoundRect(box, rad, rad, stroke)
            val label = e.index.toString()
            val tw = textPaint.measureText(label)
            val bw = (tw + w * 0.012f).coerceAtLeast(textPaint.textSize * 1.25f)
            val bh = textPaint.textSize * 1.4f
            val bx = if (box.left + bw > w) (w - bw).coerceAtLeast(0f) else box.left
            // 보통은 박스 위쪽 바깥에, 위 공간이 없으면 박스 안쪽에 배지를 둔다
            val by = if (box.top - bh >= 0f) box.top - bh else box.top
            val br = bh * 0.3f
            canvas.drawRoundRect(RectF(bx, by, bx + bw, by + bh), br, br, fill)
            val baseY = by + bh / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, bx + bw / 2f, baseY, textPaint)
            drawn++
        }
    }
}
