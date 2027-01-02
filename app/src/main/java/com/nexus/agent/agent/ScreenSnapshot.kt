package com.nexus.agent.agent

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * NOX 1.0.119 — AI 가 보는 화면 스냅샷 포매터 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  기존 [ScreenReader] 는 "clickable/editable 요소"만 골라 `[번호] 역할 "글자" @(0~1000 비율)` 한 줄로 나열했다.
 *  그래서 화면의 일반 글자(본문·메시지·라벨)는 거의 보이지 않았고, 팝업·키보드·길게 누르기 메뉴도 구분이 없었다.
 *  이 포매터는 접근성 트리에서 모은 모든 의미 있는 노드를 받아:
 *   ① 버튼뿐 아니라 `text`·`contentDescription`·`hint`·`resourceId`·OCR 이 있는 **모든 글자**를 수집
 *   ② 정확한 **화면 픽셀 중심 좌표**(@(x,y))와 속성([editable]·[scrollable]·[길게누르기])을 붙임
 *   ③ 겹치는 **빈 컨테이너·중복 텍스트를 제거**
 *   ④ **구역을 자동 분리**: [팝업] · [상단] · [본문] · [하단] · [키보드]
 *   ⑤ 1부터 시작하는 번호 `[1] 버튼 "보내기" @(910,2100)` 로 정리
 *  한다.
 */
enum class SnapWindow { MAIN, POPUP, KEYBOARD }

/** 포매터에 들어가는 화면 노드 하나 (접근성 노드·OCR 결과 공통) */
data class SnapNode(
    /** 원본 목록에서의 위치(0-based) — 서비스가 UiElement 를 다시 정렬할 때 쓴다. OCR 은 음수 */
    val sourceId: Int,
    val label: String,
    /** 접근성 클래스에서 추정한 힌트 역할 (버튼/입력창/글자 …) — 포매터가 다시 정규화한다 */
    val hintRole: String = "",
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checked: Boolean? = null,
    val focused: Boolean = false,
    val password: Boolean = false,
    val window: SnapWindow = SnapWindow.MAIN,
    val viewId: String = "",
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = width.toLong().coerceAtLeast(0) * height.toLong().coerceAtLeast(0)
}

/** 온디바이스 OCR 이 읽어 준 글자 한 줄 (화면 픽셀 좌표) */
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float = 1f,
)

/** 포매팅 결과 */
data class FormattedScreen(
    val text: String,
    /** 화면에 표시된 순서(1번 → N번)의 원본 sourceId 목록. OCR 항목은 음수다 */
    val orderedSourceIds: List<Int>,
    val signature: Int,
    val keyboardVisible: Boolean,
    val popupCount: Int,
    val totalCount: Int,
)

/** 화면 구역 */
enum class SnapRegion(val title: String) {
    POPUP("팝업"), TOP("상단"), BODY("본문"), BOTTOM("하단"), KEYBOARD("키보드"),
}

object ScreenSnapshotFormatter {

    /** 1.0.119 — 번호는 1부터 시작한다 (예: [1] 버튼 "보내기" @(910,2100)) */
    const val FIRST_INDEX = 1
    const val MAX_NODES = 160
    const val MAX_KEYBOARD_NODES = 48
    const val MAX_OCR_LINES = 40
    const val MAX_TEXT = 70

    /** 상단·하단 구역 경계 (화면 높이 비율) */
    const val TOP_BAND_RATIO = 0.14f
    const val BOTTOM_BAND_RATIO = 0.80f

    /** 중복 텍스트로 볼 겹침 비율 (작은 사각형 면적 대비 교집합) */
    const val DUPLICATE_OVERLAP = 0.55f
    /** OCR 이 접근성 텍스트와 같은 글자인지 볼 때 겹침 비율 */
    const val OCR_OVERLAP = 0.35f

    /** 1.0.119 — 키보드 헤더 문구: `키보드: 열림 (y=1420~2400)` / `키보드: 닫힘` */
    fun keyboardHeader(visible: Boolean, top: Int, bottom: Int): String =
        if (visible) "키보드: 열림 (y=$top~$bottom)" else "키보드: 닫힘"

    private fun norm(s: String): String =
        s.replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)

    private fun clean(s: String): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length > MAX_TEXT) one.take(MAX_TEXT - 1) + "…" else one
    }

    private fun overlapRatio(a: SnapNode, b: SnapNode): Float {
        val iw = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
        val ih = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        val inter = iw.toLong() * ih.toLong()
        if (inter <= 0L) return 0f
        val smaller = min(a.area, b.area).coerceAtLeast(1L)
        return inter.toFloat() / smaller.toFloat()
    }

    private fun contains(outer: SnapNode, inner: SnapNode): Boolean =
        inner.centerX in outer.left..outer.right && inner.centerY in outer.top..outer.bottom &&
            inner.area <= outer.area

    /** 역할 정규화: 편집 가능 → 입력창, 길게 누르기만 가능한 글자 → 말풍선, 클릭 가능 → 버튼, 나머지는 글자/OCR */
    fun roleOf(n: SnapNode, isOcr: Boolean = false): String = when {
        n.editable -> "입력창"
        n.longClickable && !n.clickable && n.label.isNotBlank() -> "말풍선"
        n.clickable -> "버튼"
        n.scrollable && n.label.isBlank() -> "목록"
        isOcr -> "OCR"
        else -> "글자"
    }

    /** 노드 하나를 한 줄로: `[3] 글자 "홍길동" @(240,120) [길게누르기]` */
    fun line(number: Int, n: SnapNode, isOcr: Boolean = false): String {
        val sb = StringBuilder()
        sb.append('[').append(number).append("] ").append(roleOf(n, isOcr))
        val label = if (n.password) ScreenReader.PASSWORD_MASK else clean(n.label)
        if (label.isNotEmpty()) sb.append(" \"").append(label).append('"')
        // 비슷한 버튼이 여러 개일 때만 뷰 ID 힌트 (짧은 이름)
        if (n.viewId.isNotEmpty() && (n.clickable || n.editable) && (label.isEmpty() || label.length <= 2)) {
            sb.append(" id:").append(n.viewId)
        }
        sb.append(" @(").append(n.centerX).append(',').append(n.centerY).append(')')
        val flags = mutableListOf<String>()
        if (n.editable) flags += "editable"
        if (n.scrollable) flags += "scrollable"
        if (n.longClickable) flags += "길게누르기"
        if (n.checked == true) flags += "선택됨"
        if (n.focused) flags += "포커스"
        if (n.password) flags += "비밀번호"
        if (flags.isNotEmpty()) sb.append(' ').append(flags.joinToString(" ") { "[$it]" })
        return sb.toString()
    }

    private fun regionOf(n: SnapNode, screenH: Int): SnapRegion {
        if (n.window == SnapWindow.POPUP) return SnapRegion.POPUP
        if (n.window == SnapWindow.KEYBOARD) return SnapRegion.KEYBOARD
        val cy = n.centerY
        return when {
            cy < (screenH * TOP_BAND_RATIO).toInt() -> SnapRegion.TOP
            cy > (screenH * BOTTOM_BAND_RATIO).toInt() -> SnapRegion.BOTTOM
            else -> SnapRegion.BODY
        }
    }

    /**
     * 화면을 AI 가 읽기 좋은 텍스트로 포매팅한다.
     *
     * @param nodes 접근성 트리에서 모은 노드 (팝업·키보드 창 포함)
     * @param keyboardVisible 접근성 `TYPE_INPUT_METHOD` 창이 떠 있는지
     * @param keyboardTop 키보드 창 상단 y(px). 모르면 0
     * @param keyboardBottom 키보드 창 하단 y(px). 모르면 screenH
     * @param ocr 온디바이스 OCR 보조 결과 (없으면 빈 목록)
     */
    fun format(
        nodes: List<SnapNode>,
        screenW: Int,
        screenH: Int,
        frontApp: String = "",
        ownAppInFront: Boolean = false,
        keyboardVisible: Boolean = false,
        keyboardTop: Int = 0,
        keyboardBottom: Int = 0,
        ocr: List<OcrLine> = emptyList(),
        headerExtra: String = "",
    ): FormattedScreen {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val kbShown = keyboardVisible
        val kbTop = if (keyboardTop > 0) keyboardTop else ((h * 0.62f).toInt())

        // 0) 유효한 노드만 + 라벨 정리 + 비밀번호 마스킹
        val sanitized = nodes.mapNotNull { n ->
            if (n.width <= 1 || n.height <= 1) return@mapNotNull null
            if (n.right <= 0 || n.bottom <= 0 || n.left >= w || n.top >= h) return@mapNotNull null
            val label = if (n.password) ScreenReader.PASSWORD_MASK else clean(n.label)
            n.copy(label = label)
        }.filter { n ->
            // 빈 컨테이너 제거: 글자도 없고 누를 수도·입력할 수도·스크롤할 수도 없는 노드
            n.label.isNotBlank() || n.clickable || n.editable || n.scrollable || n.longClickable
        }

        // 1) 빈 클릭 래퍼(자식 글자를 감싸는 컨테이너) 제거
        val labeled = sanitized.filter { it.label.isNotBlank() }
        val noWrappers = sanitized.filterNot { n ->
            n.window == SnapWindow.MAIN && n.label.isBlank() && n.clickable && !n.editable &&
                labeled.any { c -> c !== n && c.label.isNotBlank() && contains(n, c) }
        }

        // 2) 키보드가 열려 있으면 가려진 본문(하단) 노드는 제외한다 (팝업·키보드 자체는 유지)
        val visible = noWrappers.filterNot { n ->
            kbShown && n.window == SnapWindow.MAIN && n.centerY >= kbTop
        }

        // 3) 같은 글자가 겹치는 중복 텍스트 제거 (버튼/입력창처럼 더 의미 있는 쪽을 남긴다)
        fun richness(n: SnapNode): Int =
            (if (n.editable) 8 else 0) + (if (n.clickable) 4 else 0) + (if (n.longClickable) 2 else 0) + (if (n.label.isNotBlank()) 1 else 0)

        val dedup = mutableListOf<SnapNode>()
        for (n in visible) {
            val nl = norm(n.label)
            val idx = if (nl.isEmpty()) -1 else dedup.indexOfFirst { k ->
                norm(k.label) == nl && (overlapRatio(k, n) >= DUPLICATE_OVERLAP || (k.window == n.window && k.centerX == n.centerX && k.centerY == n.centerY))
            }
            if (idx >= 0) {
                val old = dedup[idx]
                if (richness(n) > richness(old)) dedup[idx] = n
            } else dedup += n
        }

        // 4) OCR 보조 병합: 접근성 텍스트와 겹치는 OCR 줄은 버리고, 새 글자만 'OCR' 노드로 추가
        val ocrNodes = mutableListOf<SnapNode>()
        run {
            val ocrPick = ocr.asSequence()
                .map { it.copy(text = clean(it.text)) }
                .filter { it.text.length >= 2 && it.right > it.left && it.bottom > it.top }
                .take(MAX_OCR_LINES)
                .toList()
            for ((i, o) in ocrPick.withIndex()) {
                val node = SnapNode(
                    sourceId = -(i + 1000),
                    label = o.text,
                    left = o.left, top = o.top, right = o.right, bottom = o.bottom,
                    window = SnapWindow.MAIN,
                )
                if (kbShown && node.centerY >= kbTop) continue
                val on = norm(node.label)
                val dup = dedup.any { k ->
                    k.label.isNotBlank() && overlapRatio(k, node) >= OCR_OVERLAP &&
                        (norm(k.label).contains(on) || on.contains(norm(k.label)))
                } || ocrNodes.any { k -> norm(k.label) == on && overlapRatio(k, node) >= OCR_OVERLAP }
                if (!dup) ocrNodes += node
            }
        }
        val all = dedup + ocrNodes

        // 5) 구역 분리 + 정렬 (화면 위 → 아래, 왼쪽 → 오른쪽)
        val byRegion = LinkedHashMap<SnapRegion, MutableList<SnapNode>>()
        SnapRegion.entries.forEach { byRegion[it] = mutableListOf() }
        for (n in all) byRegion.getValue(regionOf(n, h)) += n
        val cmp = compareBy<SnapNode>({ it.top / 12 }, { it.left / 12 }, { it.top }, { it.left })
        byRegion.getValue(SnapRegion.POPUP).sortWith(cmp)
        byRegion.getValue(SnapRegion.TOP).sortWith(cmp)
        byRegion.getValue(SnapRegion.BODY).sortWith(cmp)
        byRegion.getValue(SnapRegion.BOTTOM).sortWith(cmp)
        byRegion.getValue(SnapRegion.KEYBOARD).sortWith(compareBy<SnapNode>({ it.top / 24 }, { it.left }))

        val orderedRegions = listOf(
            SnapRegion.POPUP, SnapRegion.TOP, SnapRegion.BODY, SnapRegion.BOTTOM, SnapRegion.KEYBOARD,
        )
        val ordered = mutableListOf<Pair<SnapNode, SnapRegion>>()
        var number = FIRST_INDEX
        val ids = mutableListOf<Int>()
        val body = StringBuilder()
        for (r in orderedRegions) {
            val list = byRegion.getValue(r)
            if (list.isEmpty()) continue
            val capped = if (r == SnapRegion.KEYBOARD) list.take(MAX_KEYBOARD_NODES) else list
            val remaining = MAX_NODES - ordered.size
            if (remaining <= 0) break
            val take = capped.take(remaining)
            body.append('[').append(r.title).append("] ").append(take.size).append("개\n")
            for (n in take) {
                body.append(line(number, n, isOcr = n.sourceId < 0)).append('\n')
                ordered += n to r
                ids += n.sourceId
                number++
            }
        }

        // 6) 헤더
        val sb = StringBuilder()
        sb.append("앞에 있는 앱: ").append(if (ownAppInFront) "NOX(이 앱)" else frontApp.ifBlank { "알 수 없음" })
        sb.append(" · 화면 ").append(w).append('x').append(h)
        sb.append(" · ").append(keyboardHeader(kbShown, kbTop, if (keyboardBottom > 0) keyboardBottom else h))
        if (headerExtra.isNotBlank()) sb.append(" · ").append(headerExtra)
        sb.append('\n')
        sb.append("(좌표 @(x,y)=화면 픽셀 중심 · [번호]로 click/type/long_click 지정 · [팝업]=방금 뜬 메뉴·다이얼로그 · [길게누르기]=long_click 가능")
        if (kbShown) sb.append(" · 키보드가 하단을 가리므로 가려진 버튼은 보이지 않는다")
        sb.append(")\n")
        if (ownAppInFront) sb.append("(NOX 앱 화면은 목록에서 뺐습니다. 작업할 앱을 open_app 으로 여세요.)\n")
        if (ordered.isEmpty() && !ownAppInFront) {
            sb.append("(읽을 수 있는 화면 요소가 없습니다. 게임·영상·보안 화면이거나 아직 로딩 중일 수 있습니다.)\n")
        }
        sb.append(body)
        if (all.size > ordered.size) sb.append("(요소가 많아 ").append(all.size - ordered.size).append("개 생략 · 총 ").append(all.size).append("개)\n")

        // 7) 변화 감지용 시그니처
        val sig = buildString {
            append(if (ownAppInFront) "own" else frontApp).append('|').append(kbShown).append('|')
            for ((n, _) in ordered) {
                append(n.sourceId).append(':').append(n.label).append(':').append(n.left / 8).append(':')
                    .append(n.top / 8).append(':').append(n.checked).append(':').append(n.focused).append('|')
            }
        }.hashCode()

        return FormattedScreen(
            text = sb.toString(),
            orderedSourceIds = ids,
            signature = sig,
            keyboardVisible = kbShown,
            popupCount = byRegion.getValue(SnapRegion.POPUP).size,
            totalCount = all.size,
        )
    }

    /**
     * 1.0.119 — `long_click` 직후 새로 뜬 팝업/메뉴를 다음 스텝에 즉시 보여 주기 위한 요약.
     * 팝업 창이 하나도 없으면 빈 문자열.
     */
    fun popupSummary(nodes: List<SnapNode>): String {
        val pop = nodes.filter { it.window == SnapWindow.POPUP && it.label.isNotBlank() }
        if (pop.isEmpty()) return ""
        return "[팝업] " + pop.take(6).joinToString(" · ") { "\"${clean(it.label)}\"" }
    }
}
