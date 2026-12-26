package com.nexus.agent.agent

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 1.0.81 — A4 PDF 순수 레이아웃 엔진 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - A4 규격(595×842pt) · 여백 · 머리/본문/소제목/글머리/번호/인용/구분선/표 스타일
 *  - 한글·영문 혼합 자동 줄바꿈 (한글은 글자 단위, 영문 단어는 통째로, 너무 긴 영문은 글자 단위)
 *  - 내용이 길면 자동으로 다음 페이지로 넘김 (제목은 아래 내용과 붙어 있게 유지)
 *  - 하단 페이지 번호 `1 / N` 을 모든 페이지에 포함
 *  - 목표 장수 계산(`targetChars`, `pagesFor`, `fitToPages`)으로 "11장 PDF" 같은 요청 분량을 채운다
 *
 *  실제 그리기는 [PdfBuilder] 가 android.graphics.PdfDocument + Paint 로 하고,
 *  이 파일은 "어디에 무엇을 그릴지"만 계산한다. 문자 폭은 [Measure] 로 주입한다.
 */
object PdfLayout {

    // ─────────── A4 페이지 규격 (PostScript point · 1/72 inch) ───────────
    const val PAGE_W = 595f
    const val PAGE_H = 842f
    const val MARGIN_L = 56f
    const val MARGIN_R = 56f
    const val MARGIN_TOP = 58f
    const val MARGIN_BOTTOM = 64f
    const val CONTENT_W = PAGE_W - MARGIN_L - MARGIN_R      // 483pt
    const val CONTENT_TOP = MARGIN_TOP
    const val CONTENT_BOTTOM = PAGE_H - MARGIN_BOTTOM        // 778pt
    const val FOOTER_Y = PAGE_H - 30f

    /** 텍스트 폭 측정 함수 (Android: Paint.measureText, 테스트: [measureApprox]) */
    typealias Measure = (text: String, size: Float, bold: Boolean) -> Float

    enum class Style(
        val size: Float,
        val bold: Boolean,
        val italic: Boolean,
        val color: Int,
        val lineHeight: Float,
        val spaceBefore: Float,
        val spaceAfter: Float,
        val indent: Float,
    ) {
        TITLE(24f, true, false, 0xFF0F172A.toInt(), 33f, 0f, 6f, 0f),
        H1(17f, true, false, 0xFF111827.toInt(), 24f, 12f, 5f, 0f),
        H2(14f, true, false, 0xFF1E293B.toInt(), 20f, 10f, 3f, 0f),
        H3(12.5f, true, false, 0xFF1E293B.toInt(), 18f, 8f, 2f, 0f),
        BODY(11f, false, false, 0xFF1F2937.toInt(), 17.5f, 0f, 5f, 0f),
        BULLET(11f, false, false, 0xFF1F2937.toInt(), 17.5f, 0f, 2f, 10f),
        NUMBER(11f, false, false, 0xFF1F2937.toInt(), 17.5f, 0f, 2f, 12f),
        QUOTE(10.5f, false, true, 0xFF475569.toInt(), 17f, 3f, 7f, 16f),
        TABLE_HEAD(9.5f, true, false, 0xFF0F172A.toInt(), 13f, 0f, 0f, 0f),
        TABLE_CELL(9.5f, false, false, 0xFF1F2937.toInt(), 13f, 0f, 0f, 0f),
        CODE(9.5f, false, false, 0xFF334155.toInt(), 14f, 0f, 1f, 12f),
    }

    val COLOR_RULE = 0xFFCBD5E1.toInt()
    val COLOR_TITLE_RULE = 0xFF334155.toInt()
    val COLOR_QUOTE_BAR = 0xFF94A3B8.toInt()
    val COLOR_TABLE_HEAD_BG = 0xFFF1F5F9.toInt()
    val COLOR_TABLE_LINE = 0xFFCBD5E1.toInt()
    val COLOR_FOOTER = 0xFF94A3B8.toInt()
    val COLOR_CODE_BG = 0xFFF8FAFC.toInt()

    // ─────────── 그리기 명령 ───────────
    sealed class DrawOp {
        data class Text(
            val text: String, val x: Float, val baseline: Float,
            val size: Float, val bold: Boolean, val italic: Boolean, val color: Int,
        ) : DrawOp()
        data class FillRect(val x: Float, val top: Float, val w: Float, val h: Float, val color: Int) : DrawOp()
        data class StrokeRect(val x: Float, val top: Float, val w: Float, val h: Float, val color: Int, val strokeWidth: Float = 0.6f) : DrawOp()
        data class HLine(val x: Float, val y: Float, val w: Float, val color: Int, val strokeWidth: Float = 0.7f) : DrawOp()
        data class VLine(val x: Float, val y1: Float, val y2: Float, val color: Int, val strokeWidth: Float = 1.6f) : DrawOp()
    }

    data class Page(val number: Int, val ops: List<DrawOp>, val footer: DrawOp.Text)

    data class Layout(val pages: List<Page>) {
        val pageCount: Int get() = pages.size
        val allText: String get() = pages.flatMap { p -> p.ops.filterIsInstance<DrawOp.Text>().map { it.text } }.joinToString("\n")
    }

    // ─────────── 문서 블록 ───────────
    sealed class Block {
        data class Heading(val level: Int, val text: String) : Block()
        data class Paragraph(val text: String) : Block()
        data class Bullet(val text: String, val marker: String = "•", val level: Int = 0) : Block()
        data class Numbered(val marker: String, val text: String, val level: Int = 0) : Block()
        data class Quote(val text: String) : Block()
        data class Table(val rows: List<List<String>>) : Block()
        data class Code(val lines: List<String>) : Block()
        object Divider : Block()
        object Spacer : Block()
    }

    // ─────────── 문자 폭 어림값 (테스트·분량 계산용) ───────────
    /**
     * Android Paint 없이 쓰는 근사 측정. 한글 음절 ≈ 1.0em, 영문 소문자 ≈ 0.52em,
     * 대문자·숫자 ≈ 0.58em, 공백 ≈ 0.28em, 문장부호 ≈ 0.35em.
     */
    fun measureApprox(text: String, size: Float, bold: Boolean): Float {
        var w = 0f
        val k = if (bold) 1.03f else 1f
        for (ch in text) {
            w += when {
                ch == ' ' -> size * 0.28f
                ch in '\uAC00'..'\uD7A3' || ch in '\u3130'..'\u318F' || ch in '\u1100'..'\u11FF' -> size * 1.0f
                ch in 'a'..'z' -> size * 0.52f
                ch in 'A'..'Z' -> size * 0.60f
                ch in '0'..'9' -> size * 0.56f
                ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' -> size * 1.0f
                ch.isWhitespace() -> size * 0.3f
                ch in ".,;:'\"!|()[]{}" -> size * 0.30f
                ch in "-–—/\\" -> size * 0.38f
                else -> size * 0.58f
            } * k
        }
        return w
    }

    // ─────────── 인라인 마크다운 정리 ───────────
    /** `**굵게**` · `` `코드` `` · `*기울임*` 표시를 걷어 내 순수 글자로 만든다 */
    fun stripInline(raw: String): String {
        var t = raw.trim()
        t = t.replace(Regex("!\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        t = t.replace(Regex("\\[([^\\]]+)]\\(([^)]+)\\)"), "$1 ($2)")
        t = t.replace("**", "").replace("__", "").replace("~~", "")
        t = t.replace(Regex("`([^`]*)`"), "$1")
        t = t.replace(Regex("(?<![\\w*])\\*([^*\\n]+)\\*(?![\\w*])"), "$1")
        return t.replace('\u00A0', ' ').trim()
    }

    // ─────────── 마크다운 → 블록 ───────────
    fun parseBlocks(content: String): List<Block> {
        val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = ArrayList<Block>()
        var i = 0
        while (i < lines.size) {
            val rawLine = lines[i]
            val line = rawLine.trimEnd()
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> {
                    if (blocks.isNotEmpty() && blocks.last() !is Block.Spacer) blocks.add(Block.Spacer)
                    i++
                }
                trimmed.startsWith("```") -> {
                    // 코드 펜스: 안쪽 줄을 코드 블록으로
                    val code = ArrayList<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        code.add(lines[i].trimEnd())
                        i++
                    }
                    if (i < lines.size) i++
                    if (code.isNotEmpty()) blocks.add(Block.Code(code))
                }
                isTableRow(trimmed) && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim()) -> {
                    val rows = ArrayList<List<String>>()
                    rows.add(splitTableRow(trimmed))
                    i += 2
                    while (i < lines.size && isTableRow(lines[i].trim())) {
                        val cells = splitTableRow(lines[i].trim())
                        if (!isTableSeparator(lines[i].trim())) rows.add(cells)
                        i++
                    }
                    blocks.add(Block.Table(rows))
                }
                Regex("^([-*_])\\1{2,}\\s*$").matches(trimmed) -> {
                    blocks.add(Block.Divider)
                    i++
                }
                trimmed.startsWith("#### ") -> { blocks.add(Block.Heading(4, stripInline(trimmed.removePrefix("#### ")))); i++ }
                trimmed.startsWith("### ") -> { blocks.add(Block.Heading(3, stripInline(trimmed.removePrefix("### ")))); i++ }
                trimmed.startsWith("## ") -> { blocks.add(Block.Heading(2, stripInline(trimmed.removePrefix("## ")))); i++ }
                trimmed.startsWith("# ") -> { blocks.add(Block.Heading(1, stripInline(trimmed.removePrefix("# ")))); i++ }
                Regex("^#{1,6}[^#\\s]").containsMatchIn(trimmed) -> {
                    // "#제목" 처럼 공백이 빠진 경우도 제목으로
                    val lv = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 4)
                    blocks.add(Block.Heading(lv, stripInline(trimmed.drop(lv).trim())))
                    i++
                }
                trimmed.startsWith(">") -> {
                    val txt = stripInline(trimmed.trimStart('>').trim())
                    if (txt.isNotEmpty()) blocks.add(Block.Quote(txt))
                    i++
                }
                Regex("^\\s*[-*•+]\\s+").containsMatchIn(line) -> {
                    val indent = line.takeWhile { it == ' ' || it == '\t' }.length
                    val txt = stripInline(trimmed.replaceFirst(Regex("^[-*•+]\\s+"), ""))
                    blocks.add(Block.Bullet(txt, "•", (indent / 2).coerceIn(0, 3)))
                    i++
                }
                Regex("^\\s*\\d{1,2}[.)]\\s+").containsMatchIn(line) -> {
                    val indent = line.takeWhile { it == ' ' || it == '\t' }.length
                    val m = Regex("^(\\d{1,2})[.)]\\s+(.*)$").find(trimmed)
                    if (m != null) {
                        blocks.add(Block.Numbered(m.groupValues[1] + ".", stripInline(m.groupValues[2]), (indent / 2).coerceIn(0, 3)))
                    }
                    i++
                }
                else -> {
                    blocks.add(Block.Paragraph(stripInline(trimmed)))
                    i++
                }
            }
        }
        // 양 끝 Spacer 제거
        while (blocks.isNotEmpty() && blocks.last() is Block.Spacer) blocks.removeAt(blocks.size - 1)
        while (blocks.isNotEmpty() && blocks.first() is Block.Spacer) blocks.removeAt(0)
        return blocks
    }

    private fun isTableRow(t: String): Boolean {
        if (t.count { it == '|' } < 1) return false
        if (!t.startsWith("|") && t.count { it == '|' } < 2) return false
        return true
    }

    private fun isTableSeparator(t: String): Boolean =
        t.isNotEmpty() && t.all { it == '|' || it == '-' || it == ':' || it == ' ' } && t.contains('-')

    fun splitTableRow(t: String): List<String> {
        var s = t.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|")) s = s.substring(0, s.length - 1)
        return s.split('|').map { stripInline(it) }
    }

    // ─────────── 줄바꿈 ───────────
    /**
     * 한글·영문 혼합 자동 줄바꿈.
     *  - 영문 단어(공백으로 구분된 ASCII 낱말)는 통째로 유지하려고 한다 (넘치면 글자 단위로 쪼갬)
     *  - 한글은 글자 단위로 끊을 수 있다
     *  - 공백은 줄 끝/줄 머리에서 제거한다
     */
    fun wrap(text: String, maxWidth: Float, size: Float, bold: Boolean, measure: Measure): List<String> {
        val src = text.replace(Regex("\\s+"), " ").trim()
        if (src.isEmpty()) return emptyList()
        if (maxWidth <= size) return listOf(src)
        if (measure(src, size, bold) <= maxWidth) return listOf(src)
        val out = ArrayList<String>()
        val line = StringBuilder()
        var lineW = 0f
        fun flush() {
            if (line.isNotEmpty()) {
                out.add(line.toString().trimEnd())
                line.setLength(0)
                lineW = 0f
            }
        }
        // 토큰: ASCII 낱말 | 공백 | 한글/기타 글자 하나
        val tokens = ArrayList<String>()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c == ' ' -> { tokens.add(" "); i++ }
                c.code in 0x21..0x7E -> {
                    var j = i
                    while (j < src.length && src[j].code in 0x21..0x7E) j++
                    tokens.add(src.substring(i, j))
                    i = j
                }
                else -> { tokens.add(c.toString()); i++ }
            }
        }
        for (tok in tokens) {
            if (tok == " ") {
                if (line.isNotEmpty() && lineW + measure(" ", size, bold) <= maxWidth) {
                    line.append(' '); lineW += measure(" ", size, bold)
                }
                continue
            }
            val tw = measure(tok, size, bold)
            if (line.isNotEmpty() && lineW + tw > maxWidth) flush()
            if (tw <= maxWidth) {
                if (line.isEmpty()) lineW = 0f
                line.append(tok); lineW += tw
            } else {
                // 한 낱말이 한 줄을 넘으면 글자 단위로 쪼갠다
                for (ch in tok) {
                    val cw = measure(ch.toString(), size, bold)
                    if (line.isNotEmpty() && lineW + cw > maxWidth) flush()
                    line.append(ch); lineW += cw
                }
            }
        }
        flush()
        return out
    }

    // ─────────── 레이아웃 ───────────
    private class PageBuilder(val number: Int) {
        val ops = ArrayList<DrawOp>()
    }

    private class Cursor {
        var y = CONTENT_TOP
        fun atTop(): Boolean = y <= CONTENT_TOP + 0.01f
    }

    fun layout(title: String, content: String, measure: Measure = ::measureApprox): Layout {
        val pages = ArrayList<PageBuilder>()
        pages.add(PageBuilder(1))
        val cur = Cursor()

        fun curPage(): PageBuilder = pages.last()
        fun newPage() {
            pages.add(PageBuilder(pages.size + 1))
            cur.y = CONTENT_TOP
        }
        fun ensure(height: Float) {
            // 새 페이지(ops 비어 있음)에서는 더 넘기지 않는다
            if (cur.y + height > CONTENT_BOTTOM && pages.last().ops.isNotEmpty()) newPage()
        }

        /** 텍스트 한 줄을 현재 페이지에 놓고 (페이지 인덱스, top) 을 돌려준다 */
        fun addLine(text: String, style: Style, x: Float): Pair<Int, Float> {
            ensure(style.lineHeight)
            val top = cur.y
            val baseline = top + style.lineHeight * 0.76f
            val op = DrawOp.Text(text, x, baseline, style.size, style.bold, style.italic, style.color)
            curPage().ops.add(op)
            cur.y += style.lineHeight
            return (pages.size - 1) to top
        }

        fun addTextBlock(text: String, style: Style, x: Float = MARGIN_L, width: Float = CONTENT_W) {
            if (text.isBlank()) return
            val lines = wrap(text, width, style.size, style.bold, measure)
            if (lines.isEmpty()) return
            ensure(style.spaceBefore + style.lineHeight)
            if (!cur.atTop()) cur.y += style.spaceBefore
            lines.forEach { ln -> addLine(ln, style, x) }
            cur.y += style.spaceAfter
        }

        // ── 제목 ──
        val t = title.trim()
        if (t.isNotEmpty()) {
            addTextBlock(t, Style.TITLE)
            ensure(8f)
            curPage().ops.add(DrawOp.HLine(MARGIN_L, cur.y + 1f, CONTENT_W, COLOR_TITLE_RULE, 1.2f))
            cur.y += 12f
        }

        // ── 본문 블록 ──
        val blocks = parseBlocks(content)
        for ((bi, block) in blocks.withIndex()) {
            when (block) {
                is Block.Heading -> {
                    val style = when (block.level) { 1 -> Style.H1; 2 -> Style.H2; 3 -> Style.H3; else -> Style.H3 }
                    if (!cur.atTop()) cur.y += style.spaceBefore
                    val leadHeight = style.lineHeight * 2 + 16f
                    ensure(leadHeight)
                    val lines = wrap(block.text, CONTENT_W, style.size, style.bold, measure)
                    lines.forEach { ln -> addLine(ln, style, MARGIN_L) }
                    if (style == Style.H1) {
                        ensure(6f)
                        curPage().ops.add(DrawOp.HLine(MARGIN_L, cur.y + 0.5f, CONTENT_W, COLOR_RULE, 0.6f))
                        cur.y += 6f
                    } else {
                        cur.y += style.spaceAfter
                    }
                }
                is Block.Paragraph -> addTextBlock(block.text, Style.BODY)
                is Block.Bullet -> {
                    val style = Style.BULLET
                    val indent = style.indent + block.level * 12f
                    val hang = 10f
                    val x = MARGIN_L + indent
                    val lines = wrap(block.text, CONTENT_W - indent - hang, style.size, style.bold, measure)
                    lines.forEachIndexed { idx, ln ->
                        if (idx == 0) addLine(block.marker + " " + ln, style, x)
                        else addLine(ln, style, x + hang)
                    }
                    cur.y += style.spaceAfter
                }
                is Block.Numbered -> {
                    val style = Style.NUMBER
                    val indent = style.indent + block.level * 12f
                    val hang = 14f
                    val x = MARGIN_L + indent
                    val lines = wrap(block.text, CONTENT_W - indent - hang, style.size, style.bold, measure)
                    lines.forEachIndexed { idx, ln ->
                        if (idx == 0) addLine(block.marker + " " + ln, style, x)
                        else addLine(ln, style, x + hang)
                    }
                    cur.y += style.spaceAfter
                }
                is Block.Quote -> {
                    val style = Style.QUOTE
                    val x = MARGIN_L + style.indent
                    val lines = wrap(block.text, CONTENT_W - style.indent, style.size, style.bold, measure)
                    cur.y += style.spaceBefore
                    lines.forEach { ln ->
                        val (pi, top) = addLine(ln, style, x)
                        pages[pi].ops.add(0, DrawOp.VLine(MARGIN_L + 4f, top + 2f, top + style.lineHeight - 2f, COLOR_QUOTE_BAR, 1.6f))
                    }
                    cur.y += style.spaceAfter
                }
                is Block.Divider -> {
                    ensure(12f)
                    cur.y += 4f
                    curPage().ops.add(DrawOp.HLine(MARGIN_L, cur.y + 0.5f, CONTENT_W, COLOR_RULE, 0.7f))
                    cur.y += 8f
                }
                is Block.Spacer -> { cur.y += 5f }
                is Block.Code -> {
                    val style = Style.CODE
                    val pad = 5f
                    if (!cur.atTop()) cur.y += 4f
                    for (raw in block.lines) {
                        val wrapped = wrap(raw, CONTENT_W - style.indent - pad * 2, style.size, style.bold, measure).ifEmpty { listOf(" ") }
                        for (ln in wrapped) {
                            ensure(style.lineHeight + pad)
                            // 줄 배경을 먼저 깔고 글자를 얹는다
                            val top = cur.y
                            curPage().ops.add(DrawOp.FillRect(MARGIN_L + 2f, top, CONTENT_W - 2f, style.lineHeight, COLOR_CODE_BG))
                            addLine(ln, style, MARGIN_L + style.indent)
                        }
                    }
                    cur.y += 8f
                }
                is Block.Table -> layoutTable(block, pages, cur, measure, ::newPage, ::ensure)
            }
        }

        // ── 하단 페이지 번호 1 / N ──
        val total = pages.size
        val out = ArrayList<Page>(total)
        for ((idx, pb) in pages.withIndex()) {
            val footerText = pageNumberText(idx + 1, total)
            val fw = measure(footerText, 9f, false)
            val footer = DrawOp.Text(
                footerText, (PAGE_W - fw) / 2f, FOOTER_Y, 9f, false, false, COLOR_FOOTER,
            )
            out.add(Page(pb.number, pb.ops.toList(), footer))
        }
        return Layout(out)
    }

    private fun layoutTable(
        table: Block.Table,
        pages: ArrayList<PageBuilder>,
        cur: Cursor,
        measure: Measure,
        newPage: () -> Unit,
        ensure: (Float) -> Unit,
    ) {
        val cols = table.rows.maxOfOrNull { it.size } ?: 0
        if (cols == 0) return
        val colW = CONTENT_W / cols
        val padX = 4f
        val padY = 3f

        fun rowHeight(row: List<String>, header: Boolean): Float {
            val st = if (header) Style.TABLE_HEAD else Style.TABLE_CELL
            val maxLines = (0 until cols).maxOf { c ->
                val cell = row.getOrElse(c) { "" }
                wrap(cell, colW - padX * 2, st.size, st.bold, measure).ifEmpty { listOf(" ") }.size
            }
            return maxLines * st.lineHeight + padY * 2
        }

        fun drawRow(row: List<String>, header: Boolean) {
            val st = if (header) Style.TABLE_HEAD else Style.TABLE_CELL
            val h = rowHeight(row, header)
            ensure(h)
            val top = cur.y
            val ops = pages.last().ops
            if (header) ops.add(DrawOp.FillRect(MARGIN_L, top, CONTENT_W, h, COLOR_TABLE_HEAD_BG))
            for (c in 0 until cols) {
                val cx = MARGIN_L + c * colW
                ops.add(DrawOp.StrokeRect(cx, top, colW, h, COLOR_TABLE_LINE, 0.6f))
                val cell = row.getOrElse(c) { "" }
                val lines = wrap(cell, colW - padX * 2, st.size, st.bold, measure).ifEmpty { listOf("") }
                lines.forEachIndexed { li, ln ->
                    ops.add(
                        DrawOp.Text(
                            ln, cx + padX, top + padY + st.lineHeight * 0.74f + li * st.lineHeight,
                            st.size, st.bold, st.italic, st.color,
                        )
                    )
                }
            }
            cur.y += h
        }

        if (!cur.atTop()) cur.y += 4f
        val header = table.rows.first()
        var headerDrawnOnPage = -1
        drawRow(header, true)
        headerDrawnOnPage = pages.size
        for (r in 1 until table.rows.size) {
            val row = table.rows[r]
            val h = rowHeight(row, false)
            if (cur.y + h > CONTENT_BOTTOM) {
                newPage()
                if (headerDrawnOnPage != pages.size) {
                    drawRow(header, true)
                    headerDrawnOnPage = pages.size
                }
            }
            drawRow(row, false)
        }
        cur.y += 7f
    }

    // ─────────── 페이지 번호 · 장수 계산 ───────────
    fun pageNumberText(number: Int, total: Int): String = "$number / $total"

    /** 콘텐츠(제목+본문)의 페이지 수 */
    fun pagesFor(title: String, content: String, measure: Measure = ::measureApprox): Int =
        layout(title, content, measure).pageCount

    /**
     * 한 장을 꽉 채우는 대략의 글자 수 (본문 11pt · A4 · 한글 기준).
     * A4 본문 높이 720pt / 줄 높이 17.5pt ≈ 41줄 · 한 줄 약 43자 ≈ 1,760자 → 문단·제목 여백을 감안해 1,450자.
     */
    fun targetCharsPerPage(): Int = 1_450

    /** 페이지마다 앞뒤 빈 줄을 포함한 내용으로 쓸 때의 목표 글자 수 */
    fun targetChars(pages: Int): Int = (pages.coerceAtLeast(1) * targetCharsPerPage())

    /** 현재 본문이 몇 장 분량인지 (제목 포함 · 근사 측정) */
    fun pagesOfContent(content: String, title: String = "문서", measure: Measure = ::measureApprox): Int =
        pagesFor(title, content, measure)

    /** "11장" 요청에 내용이 부족한가 */
    fun isShortOf(title: String, content: String, targetPages: Int, measure: Measure = ::measureApprox): Boolean =
        pagesFor(title, content, measure) < targetPages

    /** 남은 장수를 채우기 위해 이번 차례에 쓸 글자 수 (한 번에 최대 [maxPagesPerCall]장) */
    fun charsForRemaining(title: String, content: String, targetPages: Int, maxPagesPerCall: Int = 2, measure: Measure = ::measureApprox): Int {
        val have = if (content.isBlank()) 0 else pagesFor(title, content, measure)
        val need = (targetPages - have).coerceAtLeast(1)
        return targetChars(min(need, maxPagesPerCall))
    }

    /**
     * 목표 장수에 맞게 본문을 자른다 (예: 11장 요청에 12장이 나왔을 때).
     *  - 줄 단위로 이진 탐색해 [targetPages] 장을 넘지 않는 가장 긴 앞부분을 고른다.
     *  - 마지막 줄이 문장 중간이면 문장 끝(. ! ? 다. 요.)까지만 남긴다.
     *  - 결과가 [targetPages] 장에 못 미치면(문장 정리로 잘린 경우) 그대로 돌려준다.
     */
    fun fitToPages(title: String, content: String, targetPages: Int, measure: Measure = ::measureApprox): String {
        if (targetPages <= 0) return content
        if (pagesFor(title, content, measure) <= targetPages) return content
        val lines = content.replace("\r\n", "\n").split('\n')
        var lo = 0
        var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            val candidate = lines.subList(0, mid).joinToString("\n").trimEnd()
            if (candidate.isBlank() || pagesFor(title, candidate, measure) <= targetPages) lo = mid else hi = mid - 1
        }
        var cut = lines.subList(0, lo).joinToString("\n").trimEnd()
        // 마지막 줄이 문장 중간이면 문장 끝까지 줄인다
        val lastLine = cut.substringAfterLast('\n')
        if (lastLine.isNotBlank() && !Regex("[.!?。！？\"')\\]]$|(?:다|요|함|음|임)\\.?$|^#|^- |^\\* |^\\d+[.)] ").containsMatchIn(lastLine.trim())) {
            val sentenceEnd = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf("? "), cut.lastIndexOf("! "), cut.lastIndexOf("다.\n"), cut.lastIndexOf("요.\n"))
            if (sentenceEnd > cut.length / 3) cut = cut.substring(0, sentenceEnd + 1).trimEnd()
        }
        // 문장 정리로 목표 장수보다 짧아지면 줄 경계에서 자른 결과를 그대로 쓴다 (페이지를 꽉 채운다)
        if (pagesFor(title, cut, measure) >= targetPages) return cut
        val fallback = lines.subList(0, lo).joinToString("\n").trimEnd()
        return fallback.ifBlank { cut }
    }

    /** 제목을 뺀 본문만으로 대략 몇 자가 한 장에 필요한지 (테스트·안내용) */
    fun estimatedPageCountForChars(chars: Int): Int =
        if (chars <= 0) 0 else ceil(chars.toDouble() / targetCharsPerPage()).toInt().coerceAtLeast(1)

    /** 표·인용 등 특수 블록이 문서에 있는지 (테스트용) */
    fun hasBlock(content: String, predicate: (Block) -> Boolean): Boolean = parseBlocks(content).any(predicate)

    /** 줄 수 추정 (테스트 편의) */
    fun lineCount(title: String, content: String, measure: Measure = ::measureApprox): Int =
        layout(title, content, measure).pages.sumOf { p -> p.ops.count { it is DrawOp.Text } }
}
