package com.nexus.agent.agent

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** AI 에게 보여 주는 화면 요소 하나 */
class UiElement(
    val index: Int,
    val node: AccessibilityNodeInfo,
    val role: String,
    val text: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
    val focused: Boolean,
    val password: Boolean,
    val pkg: String,
    /** 리소스 ID 의 짧은 이름 (예: btn_search). 글자가 없거나 모호한 요소를 구분하는 힌트 */
    val viewId: String = "",
) {
    /** 1.0.119 — 표시 번호([1]부터)로 다시 매긴 사본 */
    fun withIndex(newIndex: Int): UiElement = UiElement(
        newIndex, node, role, text, bounds, clickable, editable, scrollable, checked, focused, password, pkg, viewId,
    )
}

/** 한 시점의 화면 정보 */
class ScreenSnapshot(
    val elements: List<UiElement>,
    val text: String,
    val packageName: String,
    val signature: Int,
    val screenW: Int,
    val screenH: Int,
    val ownAppInFront: Boolean,
    /** 1.0.119 — TYPE_INPUT_METHOD 창이 떠 있는지 */
    val keyboardVisible: Boolean = false,
    /** 1.0.119 — 별도 팝업/메뉴/다이얼로그 창의 요소 수 */
    val popupCount: Int = 0,
)

/**
 * 1.0.119 — 접근성 트리를 AI 가 읽기 좋은 화면 스냅샷으로 바꾼다.
 *
 *  실제 포매팅은 순수 Kotlin [ScreenSnapshotFormatter] 가 맡는다:
 *   - 버튼만이 아니라 모든 의미 있는 글자(text·contentDescription·hint·viewId·OCR)
 *   - 화면 픽셀 중심 좌표 @(x,y) · 속성 [editable]/[scrollable]/[길게누르기]
 *   - [팝업] · [상단] · [본문] · [하단] · [키보드] 구역 분리 · 1번부터 번호 매김
 */
object ScreenReader {

    /** 1.0.37 — 비밀번호 입력창(isPassword)의 글자는 AI에게 보내기 전에 항상 이 값으로 가린다 */
    const val PASSWORD_MASK = "••••"

    /** 1.0.96 — 화면 면적의 이 비율(%) 이상을 덮는 clickable 래퍼(카드·목록 그룹 전체)는 [넓은영역]으로 표시한다 */
    const val WIDE_AREA_PERCENT = 45
    const val WIDE_AREA_FRACTION = WIDE_AREA_PERCENT / 100f

    private const val MAX_ELEMENTS = 160
    private const val MAX_TEXT = 70

    /** 1.0.96 — 이 요소가 화면 대부분(45% 이상)을 덮는 거대 래퍼 컨테이너인가 (안쪽의 실제 버튼과 혼동 방지) */
    fun isWideArea(width: Int, height: Int, screenW: Int, screenH: Int): Boolean =
        width > 0 && height > 0 && screenW > 0 && screenH > 0 &&
            width.toLong() * height.toLong() * 100L >= screenW.toLong() * screenH.toLong() * WIDE_AREA_PERCENT

    private class WindowBind(val root: AccessibilityNodeInfo, val pkg: String, val kind: SnapWindow)

    fun capture(windows: List<AccessibilityWindowInfo>, activeRoot: AccessibilityNodeInfo?, ownPkg: String, screenW: Int, screenH: Int): ScreenSnapshot {
        val sorted = windows.sortedByDescending { it.layer }
        val binds = mutableListOf<WindowBind>()
        var keyboardVisible = false
        var kbTop = 0
        var kbBottom = 0
        var mainAssigned = false
        var mainPkg = ""

        for (w in sorted) {
            val type = runCatching { w.type }.getOrDefault(-1)
            when (type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                    // 1.0.119 — 키보드 창(TYPE_INPUT_METHOD) 실시간 감지: 열림 여부 + 화면 좌표 범위
                    val b = Rect()
                    runCatching { w.getBoundsInScreen(b) }
                    if (b.width() > 1 && b.height() > 1) {
                        keyboardVisible = true
                        kbTop = b.top
                        kbBottom = b.bottom
                    }
                    val root = runCatching { w.root }.getOrNull() ?: continue
                    val pkg = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
                    binds += WindowBind(root, pkg, SnapWindow.KEYBOARD)
                }
                AccessibilityWindowInfo.TYPE_APPLICATION -> {
                    val root = runCatching { w.root }.getOrNull() ?: continue
                    val pkg = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
                    // 활성 창(또는 rootInActiveWindow 와 같은 창)이 본문, 나머지 앱 창(플로팅 메뉴·다이얼로그)은 [팝업]
                    val active = (activeRoot != null && root === activeRoot) || w.isActive || w.isFocused
                    val kind = when {
                        active -> SnapWindow.MAIN
                        !mainAssigned -> SnapWindow.MAIN
                        else -> SnapWindow.POPUP
                    }
                    if (kind == SnapWindow.MAIN) {
                        mainAssigned = true
                        if (mainPkg.isBlank()) mainPkg = pkg
                    }
                    binds += WindowBind(root, pkg, kind)
                }
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    // 활성 시스템 창(다이얼로그·길게 누르기 메뉴·전역 팝업)만 [팝업] 으로 포함
                    if (!(w.isActive || w.isFocused)) continue
                    val root = runCatching { w.root }.getOrNull() ?: continue
                    val pkg = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
                    binds += WindowBind(root, pkg, SnapWindow.POPUP)
                }
                else -> {}
            }
        }
        if (!mainAssigned && activeRoot != null) {
            val pkg = runCatching { activeRoot.packageName?.toString().orEmpty() }.getOrDefault("")
            binds.add(0, WindowBind(activeRoot, pkg, SnapWindow.MAIN))
            mainAssigned = true
            mainPkg = pkg
        }

        val activePkg = runCatching { activeRoot?.packageName?.toString().orEmpty() }.getOrDefault("")
        val frontPkg = activePkg.ifBlank { mainPkg }
        val ownFront = frontPkg == ownPkg

        val rawElements = mutableListOf<UiElement>()
        val snapNodes = mutableListOf<SnapNode>()
        for (b in binds) {
            if (b.pkg == ownPkg && b.kind == SnapWindow.MAIN) continue
            val before = snapNodes.size
            walk(b.root, b.pkg, b.kind, rawElements, snapNodes, 0)
            if (snapNodes.size >= MAX_ELEMENTS * 2) break
            if (b.kind == SnapWindow.KEYBOARD && snapNodes.size == before) {
                // 키보드 루트에 접근성 자식이 없어도 헤더의 키보드 열림 표시는 유지된다
            }
        }

        // 1.0.119 — 온디바이스 OCR 보조(설치돼 있을 때만 · 400ms 스로틀 · 없으면 빈 목록으로 graceful skip)
        // 1.0.123 — 액션 루프 비블로킹: 스트림이 백그라운드에서 갱신한 cachedLines 를 0ms 로 받고,
        //           속도 우선 모드(uiControlBalance < 0.35)에서는 OCR 병합을 건너뛰어 프롬프트를 가볍게 유지한다
        val ocrBalance = runCatching { com.nexus.agent.NexusApp.instance.settings.uiControlBalance }.getOrDefault(UiControlPolicy.DEFAULT_BALANCE)
        val ocr = if (UiControlPolicy.ocrWaitEnabled(ocrBalance)) runCatching { ScreenOcrAssist.lines() }.getOrDefault(emptyList()) else emptyList()
        val formatted = ScreenSnapshotFormatter.format(
            nodes = snapNodes,
            screenW = screenW,
            screenH = screenH,
            frontApp = frontPkg,
            ownAppInFront = ownFront,
            keyboardVisible = keyboardVisible,
            keyboardTop = if (keyboardVisible) kbTop else 0,
            keyboardBottom = if (keyboardVisible) kbBottom else 0,
            ocr = ocr,
            headerExtra = if (ScreenOcrAssist.available) "OCR 보조 켜짐" else "",
        )

        // 표시 번호([1]부터) 순서로 UiElement 를 다시 매긴다. OCR 항목은 번호만 차지하고 요소는 없다(좌표 tap 또는 라벨 사용).
        val elements = mutableListOf<UiElement>()
        formatted.orderedSourceIds.forEachIndexed { pos, sid ->
            if (sid >= 0 && sid < rawElements.size) {
                elements += rawElements[sid].withIndex(pos + ScreenSnapshotFormatter.FIRST_INDEX)
            }
        }
        // 1.0.122 — 변화 프레임 저장소가 비어 있지 않으면 AI 가 비전 없이도 최근 화면 변화 타임라인을 읽을 수 있게 덧붙인다
        val changeNote = runCatching {
            if (ScreenChangeStore.size() > 0) "\n" + ScreenChangeStore.toPromptSummary(3) else ""
        }.getOrDefault("").take(ScreenChangeStore.MAX_SUMMARY_CHARS + 80)
        return ScreenSnapshot(
            elements, formatted.text + changeNote, frontPkg, formatted.signature, screenW, screenH, ownFront,
            keyboardVisible = formatted.keyboardVisible,
            popupCount = formatted.popupCount,
        )
    }

    private fun walk(
        n: AccessibilityNodeInfo, pkg: String, window: SnapWindow,
        out: MutableList<UiElement>, nodes: MutableList<SnapNode>, depth: Int,
    ) {
        if (nodes.size >= MAX_ELEMENTS * 2 || depth > 40) return
        if (!n.isVisibleToUser) return
        val r = Rect(); n.getBoundsInScreen(r)
        if (r.width() <= 1 || r.height() <= 1) return

        val rawText = labelOf(n)
        // 1.0.37 — 비밀번호 필드(isPassword)의 실제 텍스트는 AI 스냅샷·시그니처로 절대 보내지 않는다
        val password = n.isPassword
        val text = if (password) PASSWORD_MASK else rawText
        val clickable = n.isClickable
        val longClickable = n.isLongClickable
        val editable = n.isEditable
        val scrollable = n.isScrollable
        val checkable = n.isCheckable
        val interesting = clickable || longClickable || editable || scrollable || checkable || text.isNotEmpty()

        // 글자 없는 클릭 영역 안에 글자가 있는 자식이 있으면, 자식의 글자를 빌려 한 줄로 합친다.
        if (interesting) {
            val shownText = if (password) PASSWORD_MASK else if (text.isEmpty() && (clickable || longClickable)) childText(n) else text
            val clipped = shownText.take(MAX_TEXT)
            val idx = out.size
            out += UiElement(
                index = idx,
                node = n,
                role = roleOf(n),
                text = clipped,
                bounds = r,
                clickable = clickable || longClickable,
                editable = editable,
                scrollable = scrollable,
                checked = if (checkable) n.isChecked else null,
                focused = n.isFocused,
                password = password,
                pkg = pkg,
                viewId = shortIdOf(n),
            )
            nodes += SnapNode(
                sourceId = idx,
                label = clipped,
                hintRole = roleOf(n),
                left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                clickable = clickable,
                longClickable = longClickable,
                editable = editable,
                scrollable = scrollable,
                checked = if (checkable) n.isChecked else null,
                focused = n.isFocused,
                password = password,
                window = window,
                viewId = shortIdOf(n),
            )
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, pkg, window, out, nodes, depth + 1)
            if (nodes.size >= MAX_ELEMENTS * 2) return
        }
    }

    /** text/contentDescription 이 없거나 너무 짧아 알아보기 힘든 글자인지 */
    private fun ambiguousText(text: String): Boolean =
        text.isEmpty() || text.length <= 2 || text.none { it.isLetterOrDigit() }

    private fun shortIdOf(n: AccessibilityNodeInfo): String =
        n.viewIdResourceName?.substringAfterLast('/')?.trim()?.take(24)
            ?.takeIf { it.isNotEmpty() && it != "null" } ?: ""

    private fun labelOf(n: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += it }
        if (n.isEditable) n.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += "힌트:$it" }
        return parts.joinToString(" / ").replace('\n', ' ')
    }

    private fun childText(n: AccessibilityNodeInfo): String {
        val acc = mutableListOf<String>()
        fun dig(x: AccessibilityNodeInfo, d: Int) {
            if (d > 4 || acc.size >= 3) return
            for (i in 0 until x.childCount) {
                val c = x.getChild(i) ?: continue
                val t = labelOf(c)
                if (t.isNotEmpty()) acc += t
                dig(c, d + 1)
            }
        }
        dig(n, 0)
        return acc.joinToString(" ")
    }

    private fun roleOf(n: AccessibilityNodeInfo): String {
        val cls = n.className?.toString().orEmpty()
        return when {
            n.isEditable -> "입력창"
            cls.endsWith("CheckBox") -> "체크박스"
            cls.endsWith("Switch") -> "스위치"
            cls.endsWith("RadioButton") -> "라디오"
            cls.endsWith("Button") || cls.endsWith("ImageButton") -> "버튼"
            cls.endsWith("ImageView") -> if (n.isClickable) "아이콘" else "이미지"
            cls.contains("WebView") -> "웹뷰"
            cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("ScrollView") || cls.endsWith("GridView") -> "목록"
            cls.endsWith("TabWidget") || cls.contains("Tab") -> "탭"
            n.isClickable -> "항목"
            else -> "글"
        }
    }
}
