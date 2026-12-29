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
)

/** 한 시점의 화면 정보 */
class ScreenSnapshot(
    val elements: List<UiElement>,
    val text: String,
    val packageName: String,
    val signature: Int,
    val screenW: Int,
    val screenH: Int,
    val ownAppInFront: Boolean,
)

/**
 * 접근성 트리를 AI 가 읽기 좋은 짧은 목록으로 바꾼다.
 * 예)  [3] 버튼 "검색" @(1210,88) 누름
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

    fun capture(windows: List<AccessibilityWindowInfo>, activeRoot: AccessibilityNodeInfo?, ownPkg: String, screenW: Int, screenH: Int): ScreenSnapshot {
        val roots = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
        val sorted = windows.sortedByDescending { it.layer }
        for (w in sorted) {
            val type = w.type
            // 앱 창은 모두, 시스템 창(알림창 등)은 지금 활성일 때만. 키보드·분할선은 뺀다.
            val include = type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                (type == AccessibilityWindowInfo.TYPE_SYSTEM && (w.isActive || w.isFocused))
            if (!include) continue
            val root = w.root ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            roots += root to pkg
        }
        if (roots.isEmpty() && activeRoot != null) roots += activeRoot to activeRoot.packageName?.toString().orEmpty()

        val frontPkg = activeRoot?.packageName?.toString() ?: roots.firstOrNull()?.second.orEmpty()
        val ownFront = frontPkg == ownPkg

        val elements = mutableListOf<UiElement>()
        for ((root, pkg) in roots) {
            if (pkg == ownPkg) continue
            walk(root, pkg, elements, 0)
            if (elements.size >= MAX_ELEMENTS) break
        }

        val sb = StringBuilder()
        sb.append("앞에 있는 앱: ").append(if (ownFront) "NOX(이 앱)" else frontPkg.ifBlank { "알 수 없음" })
        sb.append(" · 화면 ").append(screenW).append("x").append(screenH)
            .append(" (좌표는 0~1000 비율 · @(x,y)=요소 중심 좌표, 상단/하단·좌우 비교에 써라 · [넓은영역]=화면 45% 이상을 덮는 큰 클릭 래퍼라 안쪽의 실제 버튼을 우선하라)")
            .append('\n')
        if (ownFront) sb.append("(NOX 앱 화면은 목록에서 뺐습니다. 작업할 앱을 open_app 으로 여세요.)\n")
        if (elements.isEmpty() && !ownFront) sb.append("(읽을 수 있는 화면 요소가 없습니다. 게임·영상·보안 화면이거나 아직 로딩 중일 수 있습니다.)\n")
        for (e in elements) {
            sb.append('[').append(e.index).append("] ").append(e.role)
            if (e.text.isNotEmpty()) sb.append(" \"").append(e.text).append('"')
            // 글자가 없거나 모호한 클릭/입력 요소에는 뷰 ID 짧은 이름을 힌트로 붙인다 (예: id:btn_search)
            if (e.viewId.isNotEmpty() && (e.clickable || e.editable) && ambiguousText(e.text)) {
                sb.append(" id:").append(e.viewId)
            }
            // 좌표는 화면 크기와 상관없이 0~1000 비율 좌표로 보여 준다 (tap/swipe 와 같은 기준)
            sb.append(" @(").append(e.bounds.centerX() * 1000 / screenW.coerceAtLeast(1)).append(',')
                .append(e.bounds.centerY() * 1000 / screenH.coerceAtLeast(1)).append(')')
            val flags = mutableListOf<String>()
            if (e.clickable) flags += "누름"
            if (e.editable) flags += "입력"
            if (e.scrollable) flags += "스크롤"
            if (e.checked == true) flags += "선택됨"
            if (e.focused) flags += "포커스"
            if (e.password) flags += "비밀번호"
            // 1.0.96 — 화면 45% 이상을 덮는 거대 clickable 래퍼(카드·목록 그룹 전체)는 [넓은영역]으로 표시해 안쪽 버튼과 혼동하지 않게 한다
            if (e.clickable && isWideArea(e.bounds.width(), e.bounds.height(), screenW, screenH)) flags += "넓은영역"
            if (flags.isNotEmpty()) sb.append(' ').append(flags.joinToString(","))
            sb.append('\n')
        }
        if (elements.size >= MAX_ELEMENTS) sb.append("(요소가 많아 일부만 표시)\n")

        // 1.0.81 — 포커스 이동도 화면 변화로 본다 (입력창 포커스·선택된 버튼 변경을 놓치지 않게)
        val sig = elements.joinToString("|") { "${it.role}${it.text}${it.viewId}${it.bounds.top / 8}${it.bounds.left / 8}${it.checked}${it.focused}" }.hashCode()
        return ScreenSnapshot(elements, sb.toString(), frontPkg, sig, screenW, screenH, ownFront)
    }

    private fun walk(n: AccessibilityNodeInfo, pkg: String, out: MutableList<UiElement>, depth: Int) {
        if (out.size >= MAX_ELEMENTS || depth > 40) return
        if (!n.isVisibleToUser) return
        val r = Rect(); n.getBoundsInScreen(r)
        if (r.width() <= 1 || r.height() <= 1) return

        val rawText = labelOf(n)
        // 1.0.37 — 비밀번호 필드(isPassword)의 실제 텍스트는 AI 스냅샷·시그니처로 절대 보내지 않는다
        val password = n.isPassword
        val text = if (password) PASSWORD_MASK else rawText
        val clickable = n.isClickable || n.isLongClickable
        val editable = n.isEditable
        val scrollable = n.isScrollable
        val checkable = n.isCheckable
        val interesting = clickable || editable || scrollable || checkable || text.isNotEmpty()

        // 글자 없는 클릭 영역 안에 글자가 있는 자식이 있으면, 자식의 글자를 빌려 한 줄로 합친다.
        if (interesting) {
            val shownText = if (password) PASSWORD_MASK else if (text.isEmpty() && clickable) childText(n) else text
            out += UiElement(
                index = out.size,
                node = n,
                role = roleOf(n),
                text = shownText.take(MAX_TEXT),
                bounds = r,
                clickable = clickable,
                editable = editable,
                scrollable = scrollable,
                checked = if (checkable) n.isChecked else null,
                focused = n.isFocused,
                password = password,
                pkg = pkg,
                viewId = shortIdOf(n),
            )
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, pkg, out, depth + 1)
            if (out.size >= MAX_ELEMENTS) return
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
