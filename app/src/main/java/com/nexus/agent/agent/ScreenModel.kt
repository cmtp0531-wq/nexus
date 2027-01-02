package com.nexus.agent.agent

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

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
    /** 1.0.126 — 표시 번호 → OCR 글자 픽셀 좌표 (접근성 노드가 없는 OCR 번호를 정확히 탭한다) */
    val ocrPoints: Map<Int, ScreenPoint> = emptyMap(),
)

/**
 * 1.0.119 — 접근성 트리를 AI 가 읽기 좋은 화면 스냅샷으로 바꾼다.
 *
 *  실제 포매팅은 순수 Kotlin [ScreenSnapshotFormatter] 가 맡는다:
 *   - 버튼만이 아니라 모든 의미 있는 글자(text·contentDescription·hint·viewId·OCR)
 *   - 화면 픽셀 중심 좌표 @(x,y) · 속성 [editable]/[scrollable]/[길게누르기]
 *   - [팝업] · [상단] · [본문] · [하단] · [키보드] 구역 분리 · 1번부터 번호 매김
 *
 *  1.0.126 — 화면 추출 전면 강화:
 *   · 창별 수집 예산 분리 — 메인 창 [RAW_LIMIT_MAIN](640) 이 아무리 커도 팝업 [RAW_LIMIT_POPUP](120) ·
 *     키보드 [RAW_LIMIT_KEYBOARD](100) 는 각자 예산으로 반드시 수집한다 (예전 단일 320 컷오프 제거).
 *   · NOX 자기 화면(ownPkg)도 요소 트리를 실제로 수집한다 (자체 점검·테스트 가능 · ownAppInFront 헤더 유지).
 *   · stateDescription · tooltipText · paneTitle · error · rangeInfo 까지 labelOf 에서 전부 읽는다.
 */
object ScreenReader {

    /** 1.0.37 — 비밀번호 입력창(isPassword)의 글자는 AI에게 보내기 전에 항상 이 값으로 가린다 */
    const val PASSWORD_MASK = "••••"

    /** 1.0.96 — 화면 면적의 이 비율(%) 이상을 덮는 clickable 래퍼(카드·목록 그룹 전체)는 [넓은영역]으로 표시한다 */
    const val WIDE_AREA_PERCENT = 45
    const val WIDE_AREA_FRACTION = WIDE_AREA_PERCENT / 100f

    /** 1.0.126 — 표시 요소 상한 (포매터 MAX_NODES 와 동일) */
    const val MAX_ELEMENTS = 200
    /** 1.0.126 — 라벨 글자 수 상한 (70 → 120) */
    const val MAX_TEXT = 120

    /** 1.0.126 — 창별 원본 노드 수집 상한 (단일 320 컷오프 제거) */
    const val RAW_LIMIT_MAIN = 640
    const val RAW_LIMIT_POPUP = 120
    const val RAW_LIMIT_KEYBOARD = 100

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
                    // 1.0.127 — 시스템 다이얼로그·메뉴·시트·패널은 isActive/isFocused=false 로 넘어오기도 한다.
                    //           root 가 있고 화면 내 유효 크기가 있으면 [팝업]으로 읽는다 (키보드 TYPE_INPUT_METHOD·NOX 자체 오버레이 알약은 기존 규칙대로 분리)
                    val root = runCatching { w.root }.getOrNull() ?: continue
                    val b = Rect()
                    runCatching { w.getBoundsInScreen(b) }
                    val validSize = b.width() > 1 && b.height() > 1 && b.right > 0 && b.bottom > 0 && b.left < screenW && b.top < screenH
                    if (!(w.isActive || w.isFocused) && !validSize) continue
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
            // 1.0.126 — 창별 예산 분리: 메인 창이 아무리 커도 팝업·키보드는 각자의 예산으로 반드시 수집한다.
            //           NOX 자기 화면(ownPkg)도 실제 요소 트리를 수집한다 (자체 점검 가능 · ownAppInFront 헤더는 유지).
            val budget = when (b.kind) {
                SnapWindow.MAIN -> RAW_LIMIT_MAIN
                SnapWindow.POPUP -> RAW_LIMIT_POPUP
                SnapWindow.KEYBOARD -> RAW_LIMIT_KEYBOARD
            }
            walk(b.root, b.pkg, b.kind, rawElements, snapNodes, 0, snapNodes.size + budget)
        }

        // 1.0.119 — 온디바이스 OCR 보조(설치돼 있을 때만 · 400ms 스로틀 · 없으면 빈 목록으로 graceful skip)
        // 1.0.123 — 액션 루프 비블로킹: 스트림이 백그라운드에서 갱신한 cachedLines 를 0ms 로 받고,
        //           속도 우선 모드(uiControlBalance < 0.35)에서는 OCR 병합을 건너뛰어 프롬프트를 가볍게 유지한다
        // 1.0.126 — 희소 화면(요소 8개 이하)이면 속도 우선 모드에서도 0ms 캐시(cachedLines)를 합쳐 즉석 OCR 결과를 읽는다
        val ocrBalance = runCatching { com.nexus.agent.NexusApp.instance.settings.uiControlBalance }.getOrDefault(UiControlPolicy.DEFAULT_BALANCE)
        val sparseScreen = !ownFront && snapNodes.size <= OcrOnDemandPolicy.SPARSE_NODE_LIMIT
        val ocr = when {
            UiControlPolicy.ocrWaitEnabled(ocrBalance) -> runCatching { ScreenOcrAssist.lines() }.getOrDefault(emptyList())
            sparseScreen -> runCatching { ScreenOcrAssist.cachedLines() }.getOrDefault(emptyList())
            else -> emptyList()
        }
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

        // 표시 번호([1]부터) 순서로 UiElement 를 다시 매긴다. OCR 항목은 번호만 차지하고 요소는 없지만
        // 1.0.126 부터 formatted.ocrPoints[번호] 로 정확한 픽셀 좌표를 함께 보관한다 (번호 밀림·오클릭 0).
        val elements = mutableListOf<UiElement>()
        formatted.orderedSourceIds.forEachIndexed { pos, sid ->
            if (sid >= 0 && sid < rawElements.size) {
                elements += rawElements[sid].withIndex(pos + ScreenSnapshotFormatter.FIRST_INDEX)
            }
        }
        val ocrPoints = formatted.ocrPoints
        // 1.0.122 — 변화 프레임 저장소가 비어 있지 않으면 AI 가 비전 없이도 최근 화면 변화 타임라인을 읽을 수 있게 덧붙인다
        val changeNote = runCatching {
            if (ScreenChangeStore.size() > 0) "\n" + ScreenChangeStore.toPromptSummary(3) else ""
        }.getOrDefault("").take(ScreenChangeStore.MAX_SUMMARY_CHARS + 80)
        return ScreenSnapshot(
            elements, formatted.text + changeNote, frontPkg, formatted.signature, screenW, screenH, ownFront,
            keyboardVisible = formatted.keyboardVisible,
            popupCount = formatted.popupCount,
            ocrPoints = ocrPoints,
        )
    }

    private fun walk(
        n: AccessibilityNodeInfo, pkg: String, window: SnapWindow,
        out: MutableList<UiElement>, nodes: MutableList<SnapNode>, depth: Int, stopAt: Int,
    ) {
        if (nodes.size >= stopAt || depth > 40) return
        val r = Rect(); n.getBoundsInScreen(r)
        // 1.0.127 — 부모 컨테이너 하나가 isVisibleToUser=false 로 찍혀도 자식 버튼이 화면에 다 보이는 경우가 많다 (One UI·WebView·Compose·RecyclerView).
        //           기존 서브트리 절단을 제거하고, 자신만 interesting 수집에서 제외하되 자식 노드는 반드시 계속 재귀 탐색한다.
        val visible = n.isVisibleToUser && r.width() > 1 && r.height() > 1
        if (visible) {
            val rawText = labelOf(n)
            // 1.0.37 — 비밀번호 필드(isPassword)의 실제 텍스트는 AI 스냅샷·시그니처로 절대 보내지 않는다
            val password = n.isPassword
            val text = if (password) PASSWORD_MASK else rawText
            // 1.0.127 — Compose·Flutter·WebView·커스텀 뷰는 isClickable=false 여도 actionList 에 ACTION_CLICK/ACTION_LONG_CLICK 만 있는 진짜 버튼이 많다
            val clickable = n.isClickable || hasClickAction(n)
            val longClickable = n.isLongClickable || hasLongClickAction(n)
            val editable = n.isEditable
            val scrollable = n.isScrollable
            val checkable = n.isCheckable
            val interesting = clickable || longClickable || editable || scrollable || checkable || text.isNotEmpty()

            // 글자 없는 클릭 영역 안에 글자가 있는 자식이 있으면, 자식의 글자를 빌려 한 줄로 합친다.
            if (interesting) {
                val shownText = if (password) PASSWORD_MASK else if (text.isEmpty() && (clickable || longClickable)) childText(n) else text
                val clipped = shownText.take(MAX_TEXT)
                val idx = out.size
                val roleHint = roleOf(n)
                val viewId = shortIdOf(n)
                // 1.0.126 — 누락됐던 접근성 텍스트·상태 필드 전면 수집
                val stateDesc = runCatching { if (Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString()?.trim().orEmpty() else "" }.getOrDefault("")
                val tooltip = runCatching { if (Build.VERSION.SDK_INT >= 28) n.tooltipText?.toString()?.trim().orEmpty() else "" }.getOrDefault("")
                val paneTitle = runCatching { if (Build.VERSION.SDK_INT >= 28) n.paneTitle?.toString()?.trim().orEmpty() else "" }.getOrDefault("")
                val error = runCatching { n.error?.toString()?.trim().orEmpty() }.getOrDefault("")
                val range = rangeTextOf(n).orEmpty()
                val selected = runCatching { n.isSelected }.getOrDefault(false)
                val enabled = runCatching { n.isEnabled }.getOrDefault(true)
                val heading = runCatching { if (Build.VERSION.SDK_INT >= 28) n.isHeading else false }.getOrDefault(false)
                out += UiElement(
                    index = idx,
                    node = n,
                    role = roleHint,
                    text = clipped,
                    bounds = r,
                    clickable = clickable || longClickable,
                    editable = editable,
                    scrollable = scrollable,
                    checked = if (checkable) n.isChecked else null,
                    focused = n.isFocused,
                    password = password,
                    pkg = pkg,
                    viewId = viewId,
                )
                nodes += SnapNode(
                    sourceId = idx,
                    label = clipped,
                    hintRole = roleHint,
                    left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                    clickable = clickable,
                    longClickable = longClickable,
                    editable = editable,
                    scrollable = scrollable,
                    checked = if (checkable) n.isChecked else null,
                    focused = n.isFocused,
                    password = password,
                    window = window,
                    viewId = viewId,
                    stateDescription = stateDesc,
                    tooltipText = tooltip,
                    paneTitle = paneTitle,
                    error = error,
                    rangeInfo = range,
                    selected = selected,
                    enabled = enabled,
                    heading = heading,
                )
            }
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, pkg, window, out, nodes, depth + 1, stopAt)
            if (nodes.size >= stopAt) return
        }
    }

    /** 1.0.127 — actionList 에 ACTION_CLICK 이 있는지 (isClickable=false 인 Compose·WebView·커스텀 버튼 인식) */
    private fun hasClickAction(n: AccessibilityNodeInfo): Boolean =
        runCatching { n.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true }.getOrDefault(false)

    /** 1.0.127 — actionList 에 ACTION_LONG_CLICK 이 있는지 */
    private fun hasLongClickAction(n: AccessibilityNodeInfo): Boolean =
        runCatching { n.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK } == true }.getOrDefault(false)

    /** text/contentDescription 이 없거나 너무 짧아 알아보기 힘든 글자인지 */
    private fun ambiguousText(text: String): Boolean =
        text.isEmpty() || text.length <= 2 || text.none { it.isLetterOrDigit() }

    private fun shortIdOf(n: AccessibilityNodeInfo): String =
        n.viewIdResourceName?.substringAfterLast('/')?.trim()?.take(24)
            ?.takeIf { it.isNotEmpty() && it != "null" } ?: ""

    /**
     * 1.0.126 — 화면에서 읽을 수 있는 모든 글자·보조 텍스트를 모은다:
     *  text · contentDescription · tooltipText(아이콘 버튼 실제 이름) · paneTitle(다이얼로그·시트·화면 제목) ·
     *  stateDescription(탭 선택됨/켜짐/꺼짐 …) · hintText · error(입력창 검증 오류) · rangeInfo(슬라이더·진행률 값%)
     */
    private fun labelOf(n: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += it }
        if (Build.VERSION.SDK_INT >= 28) {
            runCatching { n.tooltipText?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += it }
            runCatching { n.paneTitle?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += it }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { n.stateDescription?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += "상태:$it" }
        }
        if (n.isEditable) n.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += "힌트:$it" }
        runCatching { n.error?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += "오류:$it" }
        rangeTextOf(n)?.takeIf { it.isNotEmpty() && it !in parts }?.let { parts += it }
        return parts.joinToString(" / ").replace('\n', ' ')
    }

    /** 1.0.126 — RangeInfo.type 이 정의되지 않은 값 (플래트폼 상수 대신 숫자 0) */
    private const val RANGE_TYPE_UNDEFINED = 0

    /** 1.0.126 — 슬라이더·진행률(RangeInfo)을 `값:현재/최대 (N%)` 로 읽는다 */
    private fun rangeTextOf(n: AccessibilityNodeInfo): String? {
        val ri = runCatching { n.rangeInfo }.getOrNull() ?: return null
        return runCatching {
            val type = ri.type
            if (type == RANGE_TYPE_UNDEFINED) return null
            val cur = ri.current
            val maxV = ri.max
            val minV = ri.min
            if (maxV.isNaN() || maxV <= minV) return null
            val pct = (((cur - minV) / (maxV - minV)) * 100f).toInt().coerceIn(0, 100)
            if (type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT) {
                "값:${pct}%"
            } else {
                val fmt = { v: Float -> if (v == v.toInt().toFloat()) v.toInt().toString() else String.format(Locale.US, "%.1f", v) }
                "값:${fmt(cur)}/${fmt(maxV)} (${pct}%)"
            }
        }.getOrNull()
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
        val range = runCatching { n.rangeInfo }.getOrNull()
        val hasRange = range != null && range.type != RANGE_TYPE_UNDEFINED
        return when {
            n.isEditable -> "입력창"
            cls.endsWith("CheckBox") -> "체크박스"
            cls.endsWith("Switch") || cls.endsWith("ToggleButton") -> "스위치"
            cls.endsWith("RadioButton") -> "라디오"
            cls.endsWith("SeekBar") || cls.endsWith("ProgressBar") || hasRange -> "슬라이더"
            cls.endsWith("Button") || cls.endsWith("ImageButton") -> "버튼"
            cls.endsWith("ImageView") -> if (n.isClickable || hasClickAction(n)) "아이콘" else "이미지"
            cls.contains("WebView") -> "웹뷰"
            cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("ScrollView") || cls.endsWith("GridView") -> "목록"
            cls.endsWith("TabWidget") || cls.contains("Tab") -> "탭"
            Build.VERSION.SDK_INT >= 28 && runCatching { n.isHeading }.getOrDefault(false) -> "제목"
            n.isClickable || hasClickAction(n) -> "항목"
            else -> "글"
        }
    }
}
