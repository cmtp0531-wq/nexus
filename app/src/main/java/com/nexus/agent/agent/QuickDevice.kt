package com.nexus.agent.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** 1.0.52 — [QuickCommands] 를 실제로 실행한다. AI 호출 0회. 실행할 수 없으면 null → AI 조작 루프가 이어받는다. */
class QuickDevice(private val ctx: Context, private val svc: NexusAccessibilityService?) {

    data class Done(val ok: Boolean, val answer: String, val leftApp: Boolean = false)

    suspend fun run(cmd: QuickCommands.Cmd): Done? = when (cmd) {
        is QuickCommands.Cmd.Press -> press(cmd.what)
        is QuickCommands.Cmd.Scroll -> scroll(cmd)
        is QuickCommands.Cmd.Volume -> volume(cmd)
        is QuickCommands.Cmd.Playback -> playback(cmd.what)
        is QuickCommands.Cmd.Torch -> torch(cmd.on)
        is QuickCommands.Cmd.Tap -> tap(cmd)
        is QuickCommands.Cmd.Type -> type(cmd.text)
        is QuickCommands.Cmd.Search -> search(cmd)
    }

    private fun press(what: QuickCommands.Global): Done? {
        val s = svc ?: return null
        val (action, answer) = when (what) {
            QuickCommands.Global.BACK -> AccessibilityService.GLOBAL_ACTION_BACK to "뒤로 갔어요."
            QuickCommands.Global.HOME -> AccessibilityService.GLOBAL_ACTION_HOME to "홈 화면으로 갔어요."
            QuickCommands.Global.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS to "최근 앱을 열었어요."
            QuickCommands.Global.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS to "알림창을 열었어요."
            QuickCommands.Global.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS to "빠른 설정을 열었어요."
            QuickCommands.Global.SCREENSHOT -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT to "화면을 캡처했어요."
            QuickCommands.Global.LOCK -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN to "화면을 잠갔어요."
        }
        return if (s.performGlobalAction(action)) Done(true, answer, leftApp = true) else null
    }

    private suspend fun scroll(cmd: QuickCommands.Cmd.Scroll): Done? {
        val s = svc ?: return null
        var last = 0
        val rounds = if (cmd.toEnd) 14 else cmd.times
        repeat(rounds) {
            val snap = runCatching { s.snapshot() }.getOrNull() ?: return null
            if (snap.ownAppInFront) return null
            if (cmd.toEnd && it > 0 && snap.signature == last) return Done(true, "끝까지 움직였어요.", leftApp = true)
            last = snap.signature
            if (!ScreenActions.scroll(s, null, snap, cmd.dir.key)) return null
            if (cmd.toEnd) s.awaitIdle(60, quietMs = 60, maxMs = 400)
        }
        return Done(true, if (cmd.toEnd) "끝까지 움직였어요." else "화면을 움직였어요.", leftApp = true)
    }

    private fun volume(cmd: QuickCommands.Cmd.Volume): Done? {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return null
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val cur = am.getStreamVolume(stream)
        val pct = cmd.percent
        val target = if (pct != null) Math.round(max * pct / 100f) else (cur + cmd.delta).coerceIn(0, max)
        return runCatching {
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            Done(true, if (target == 0) "소리를 껐어요." else "볼륨을 ${target * 100 / max}%로 맞췄어요.")
        }.getOrNull()
    }

    private fun playback(what: QuickCommands.Media): Done? {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return null
        // 재생할 것이 없는 상태에서 '재생해'는 무엇을 틀지 알 수 없으니 AI 에게 넘긴다
        if (what != QuickCommands.Media.PLAY && !am.isMusicActive) return null
        val (key, answer) = when (what) {
            QuickCommands.Media.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY to "재생했어요."
            QuickCommands.Media.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE to "일시정지했어요."
            QuickCommands.Media.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT to "다음 곡으로 넘겼어요."
            QuickCommands.Media.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "이전 곡으로 돌아갔어요."
        }
        val t = SystemClock.uptimeMillis()
        return runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, key, 0))
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, key, 0))
            Done(true, answer)
        }.getOrNull()
    }

    private fun torch(on: Boolean): Done? = runCatching {
        val cm = ctx.getSystemService(CameraManager::class.java) ?: return null
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return null
        cm.setTorchMode(id, on)
        Done(true, if (on) "손전등을 켰어요." else "손전등을 껐어요.")
    }.getOrNull()

    private suspend fun tap(cmd: QuickCommands.Cmd.Tap): Done? {
        val s = svc ?: return null
        val snap = runCatching { s.snapshot() }.getOrNull() ?: return null
        if (snap.ownAppInFront) return null
        val el = ScreenActions.find(snap, cmd.label, strict = true) ?: return null
        val ok = if (cmd.long) {
            el.node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) || s.longPress(el.bounds.exactCenterX(), el.bounds.exactCenterY())
        } else ScreenActions.click(s, el)
        return if (ok) Done(true, "'${cmd.label}' 눌렀어요.", leftApp = true) else null
    }

    private suspend fun type(text: String): Done? {
        val s = svc ?: return null
        val snap = runCatching { s.snapshot() }.getOrNull() ?: return null
        if (snap.ownAppInFront) return null
        val el = snap.elements.firstOrNull { it.editable && it.focused } ?: snap.elements.firstOrNull { it.editable } ?: return null
        if (el.password) return null
        val (ok, _) = s.smartType(el, text, append = false, submit = false)
        return if (ok) Done(true, "입력했어요.", leftApp = true) else null
    }

    private fun search(cmd: QuickCommands.Cmd.Search): Done? {
        val uri = Uri.parse(cmd.site.url + Uri.encode(cmd.query))
        fun fire(pkg: String?): Boolean = runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (pkg != null) setPackage(pkg) })
        }.isSuccess
        return if (fire(cmd.site.pkg) || fire(null)) Done(true, "${cmd.site.label}에서 '${cmd.query}' 검색했어요.", leftApp = true) else null
    }
}

/** 1.0.52 — 누르기·밀기·글자로 찾기 공용 동작 (빠른 명령과 AI 조작 루프가 함께 쓴다) */
object ScreenActions {

    fun find(snap: ScreenSnapshot, label: String, strict: Boolean = false): UiElement? {
        val items = snap.elements.map {
            LabelMatcher.Item(it.index, it.text, it.viewId, it.clickable || it.editable, it.bounds.width() * it.bounds.height())
        }
        return LabelMatcher.best(label, items, strict)?.let { hit ->
            // 1.0.119 — UiElement.index 는 [1]부터 시작하는 표시 번호다
            // 1.0.126 — 0-based 로 추측하던 getOrNull 오클릭 폴백 제거: index == hit.index 정확 일치만
            snap.elements.firstOrNull { it.index == hit.index }
        }
    }

    /**
     * 1.0.119 [B-2] — 글자 노드가 clickable/longClickable 이 아니어도 실제로 누를 수 있는 부모 노드를 찾는다.
     * (예: 카톡 말풍선 글자는 longClickable 부모 안에 있다)
     */
    fun tapAncestor(node: AccessibilityNodeInfo?, long: Boolean = false): AccessibilityNodeInfo? {
        var n = node?.parent
        var depth = 0
        while (n != null && depth < 6) {
            val ok = (if (long) n.isLongClickable else n.isClickable) && n.isEnabled
            if (ok) return n
            n = n.parent
            depth++
        }
        return null
    }

    /** 클릭 가능한 부모의 bounds 로 누를 위치를 보정한다 (부모가 없거나 더 작으면 원래 bounds 유지) */
    fun effectiveClickBounds(node: AccessibilityNodeInfo?, bounds: Rect, long: Boolean = false): Rect {
        val direct = if (long) node?.isLongClickable == true else node?.isClickable == true
        if (direct) return bounds
        val anc = tapAncestor(node, long) ?: return bounds
        val r = Rect()
        runCatching { anc.getBoundsInScreen(r) }
        if (r.width() <= 1 || r.height() <= 1) return bounds
        // 너무 큰 래퍼(목록 전체 등)로 보정하면 엉내 곳을 누르므로 면적이 원래의 6배 이내일 때만 쓴다
        val origArea = bounds.width().toLong().coerceAtLeast(1) * bounds.height().toLong().coerceAtLeast(1)
        val ancArea = r.width().toLong() * r.height().toLong()
        return if (ancArea in 1..(origArea * 6)) r else bounds
    }

    /** 화면이 바뀌는 중이면 [label] 이 나타날 때까지 짧게 기다린다 (AI 에게 다시 묻지 않고 이어 누르기) */
    suspend fun awaitLabel(svc: NexusAccessibilityService, label: String, first: ScreenSnapshot?, maxMs: Long = 2_500L): Pair<ScreenSnapshot, UiElement>? {
        first?.let { s -> find(s, label)?.let { return s to it } }
        val end = SystemClock.uptimeMillis() + maxMs
        while (SystemClock.uptimeMillis() < end) {
            delay(70)
            val s = runCatching { svc.snapshot() }.getOrNull() ?: continue
            find(s, label)?.let { return s to it }
        }
        return null
    }

    suspend fun click(svc: NexusAccessibilityService, el: UiElement): Boolean {
        var n: AccessibilityNodeInfo? = el.node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable && n.isEnabled) {
                if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            n = n.parent
            depth++
        }
        // 클릭 동작이 없는 요소(웹뷰 등)는 실제 손가락처럼 그 위치를 누른다
        return svc.tap(el.bounds.exactCenterX(), el.bounds.exactCenterY())
    }

    suspend fun scroll(svc: NexusAccessibilityService, el: UiElement?, snap: ScreenSnapshot?, dir: String): Boolean {
        val target = el?.takeIf { it.scrollable } ?: snap?.elements?.filter { it.scrollable }?.maxByOrNull { it.bounds.width() * it.bounds.height() }
        if (target != null) {
            val specific = when (dir) {
                "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
                "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
                "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
                else -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            }
            if (target.node.performAction(specific.id)) return true
            val generic = if (dir == "up" || dir == "left") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if (target.node.performAction(generic)) return true
        }
        // 스크롤 동작이 없으면 손가락으로 밀기
        val (w, h) = svc.screenSize()
        val b = target?.bounds
        val cx = b?.exactCenterX() ?: (w / 2f)
        val cy = b?.exactCenterY() ?: (h / 2f)
        val dy = (b?.height() ?: h) * 0.35f
        val dx = (b?.width() ?: w) * 0.35f
        return when (dir) {
            "up" -> svc.swipe(cx, cy - dy, cx, cy + dy, 220)
            "left" -> svc.swipe(cx - dx, cy, cx + dx, cy, 220)
            "right" -> svc.swipe(cx + dx, cy, cx - dx, cy, 220)
            else -> svc.swipe(cx, cy + dy, cx, cy - dy, 220)
        }
    }
}
