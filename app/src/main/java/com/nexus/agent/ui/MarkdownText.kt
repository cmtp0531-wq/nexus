package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 1.0.30 — 채팅 말풍선용 마크다운 렌더링.
 * AI 답변의 제목(#)·구분선(---)·인용/콜아웃 박스(>)·표(| a | b |)·목록(-, 1.)·
 * 인라인(**굵게**, *기울임*, `코드`, [1] 출처)을 날것 기호 대신 실제 UI 로 그린다.
 * 블록 파싱은 순수 Kotlin 이라 단위 테스트로 검증한다.
 */

enum class MdAlign { LEFT, CENTER, RIGHT }

sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class ListItem(val ordered: Boolean, val number: Int, val text: String, val indent: Int = 0) : MdBlock
    data class Quote(val lines: List<String>) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>, val aligns: List<MdAlign> = emptyList()) : MdBlock
    object Divider : MdBlock
    /** 1.0.73 — 블록 수식 ($$...$$ · \[...\]) — 부드러운 배경 박스로 따로 그린다 */
    data class MathBlock(val text: String) : MdBlock
}

enum class MdInlineStyle { BOLD, ITALIC, CODE, CITATION, MATH }

data class MdSpan(val start: Int, val end: Int, val style: MdInlineStyle)

data class MdInline(val text: String, val spans: List<MdSpan>)

private val mdHeadingRe = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
private val mdDividerRe = Regex("""^\s*(?:[-*_]\s*){3,}$""")
private val mdTableSepRe = Regex("""^\s*\|?\s*:?-{2,}:?\s*(?:\|\s*:?-{2,}:?\s*)+\|?\s*$""")
private val mdListRe = Regex("""^(\s*)([-*+•]|\d+[.)])\s+(.*)$""")

/** 마크다운 본문을 블록 목록으로 나눈다. 코드 블록(```)은 [splitMessage] 가 먼저 떼어 낸 뒤의 일반 글에 쓴다. */
fun parseMarkdownBlocks(text: String): List<MdBlock> {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MdBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        if (trimmed.isEmpty()) { i++; continue }

        // 제목 # ~ ####
        val hm = mdHeadingRe.matchEntire(trimmed)
        if (hm != null) {
            blocks += MdBlock.Heading(hm.groupValues[1].length.coerceIn(1, 4), hm.groupValues[2].trim())
            i++
            continue
        }

        // 구분선 ---, ***, ___
        if (mdDividerRe.matches(trimmed)) {
            blocks += MdBlock.Divider
            i++
            continue
        }

        // 1.0.73 — 블록 수식 $$...$$ · \[...\] 는 별도 수식 블록으로
        matchBlockMath(lines, i)?.let { (body, next) ->
            blocks += MdBlock.MathBlock(LatexMath.toUnicode(body))
            i = next
            continue
        }

        // 인용 / 콜아웃 박스 > ...
        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            var j = i
            while (j < lines.size) {
                val q = lines[j].trim()
                if (q.startsWith(">")) {
                    var c = lines[j].trimStart().removePrefix(">")
                    if (c.startsWith(" ")) c = c.substring(1)
                    quoteLines += c.trimEnd()
                    j++
                } else if (q.isEmpty() && j + 1 < lines.size && lines[j + 1].trim().startsWith(">")) {
                    quoteLines += ""
                    j++
                } else break
            }
            while (quoteLines.isNotEmpty() && quoteLines.last().isBlank()) quoteLines.removeAt(quoteLines.lastIndex)
            blocks += MdBlock.Quote(quoteLines)
            i = j
            continue
        }

        // 마크다운 표 | a | b | + |---|---|
        if (line.contains('|') && i + 1 < lines.size && mdTableSepRe.matches(lines[i + 1].trim())) {
            val header = splitTableRow(line)
            val sepCells = splitTableRow(lines[i + 1])
            val aligns = sepCells.map { c ->
                when {
                    c.startsWith(":") && c.endsWith(":") -> MdAlign.CENTER
                    c.endsWith(":") -> MdAlign.RIGHT
                    else -> MdAlign.LEFT
                }
            }
            var j = i + 2
            val rows = mutableListOf<List<String>>()
            while (j < lines.size) {
                val l = lines[j]
                val lt = l.trim()
                if (lt.isEmpty() || !l.contains('|') || mdTableSepRe.matches(lt)) break
                rows += splitTableRow(l)
                j++
            }
            blocks += MdBlock.Table(header, rows, aligns)
            i = j
            continue
        }

        // 목록 - / * / + / 1. / 1)
        val lm = mdListRe.matchEntire(line)
        if (lm != null) {
            val leading = lm.groupValues[1].replace("\t", "  ").length
            val marker = lm.groupValues[2]
            val ordered = marker.first().isDigit()
            val number = if (ordered) marker.dropLast(1).toIntOrNull() ?: 1 else 0
            var itemText = lm.groupValues[3].trimEnd()
            var j = i + 1
            // 이어지는 들여쓰기 줄은 같은 항목 본문으로 붙인다
            while (j < lines.size) {
                val nl = lines[j]
                val nt = nl.trim()
                if (nt.isEmpty() || mdListRe.matches(nl) || mdHeadingRe.matches(nt) || mdDividerRe.matches(nt) ||
                    nt.startsWith(">") || (nl.contains('|') && j + 1 < lines.size && mdTableSepRe.matches(lines[j + 1].trim()))
                ) break
                if (nl.firstOrNull()?.isWhitespace() == true) {
                    itemText += "\n" + nt
                    j++
                } else break
            }
            blocks += MdBlock.ListItem(ordered, number, itemText, leading / 2)
            i = j
            continue
        }

        // 일반 문단 — 빈 줄이나 다른 블록 시작 전까지 줄바꿈을 유지한다
        val para = mutableListOf<String>()
        var j = i
        while (j < lines.size) {
            val l = lines[j]
            val lt = l.trim()
            if (lt.isEmpty()) break
            if (j > i) {
                if (mdHeadingRe.matches(lt) || mdDividerRe.matches(lt) || lt.startsWith(">") ||
                    mdListRe.matches(l) ||
                    (l.contains('|') && j + 1 < lines.size && mdTableSepRe.matches(lines[j + 1].trim()))
                ) break
            }
            para += l.trimEnd()
            j++
        }
        blocks += MdBlock.Paragraph(para.joinToString("\n"))
        i = j
    }
    return blocks
}

/** 1.0.73 — 블록 수식($$...$$ · \[...\])을 한 덩어리로 모은다. 닫히지 않거나 뒤에 글이 붙으면 null(일반 문단). */
private fun matchBlockMath(lines: List<String>, start: Int): Pair<String, Int>? {
    val t = lines[start].trim()
    val open: String
    val close: String
    when {
        t.startsWith("$$") -> { open = "$$"; close = "$$" }
        t.startsWith("\\[") -> { open = "\\["; close = "\\]" }
        else -> return null
    }
    val afterOpen = t.substring(open.length)
    val same = afterOpen.indexOf(close)
    if (same >= 0) {
        // 같은 줄에서 닫히되 뒤에 다른 글이 없을 때만 블록 수식
        if (afterOpen.substring(same + close.length).isNotBlank()) return null
        val body = afterOpen.substring(0, same)
        return if (body.isNotBlank()) body to (start + 1) else null
    }
    val body = StringBuilder(afterOpen)
    var j = start + 1
    while (j < lines.size) {
        val l = lines[j]
        val idx = l.indexOf(close)
        if (idx >= 0) {
            body.append('\n').append(l.substring(0, idx))
            return if (body.isNotBlank()) body.toString() to (j + 1) else null
        }
        body.append('\n').append(l)
        j++
    }
    return null
}

private fun splitTableRow(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|")) s = s.dropLast(1)
    return s.split('|').map { it.trim() }
}

/** 인라인 마크다운(**굵게**, *기울임*, `코드`, [1] 출처)을 기호를 뺀 글과 스팬으로 바꾼다. */
fun parseInlineMarkdown(src: String): MdInline {
    val out = StringBuilder(src.length)
    val spans = mutableListOf<MdSpan>()
    parseInlineInto(src, out, spans)
    return MdInline(out.toString(), spans)
}

private fun parseInlineInto(src: String, out: StringBuilder, spans: MutableList<MdSpan>) {
    var i = 0
    while (i < src.length) {
        val c = src[i]
        // 1.0.73 — 인라인 LaTeX 수식: $$...$$ · \(...\) · $...$ (금액 $10·$39.99 는 제외)
        if (c == '\\' && i + 1 < src.length && src[i + 1] == '(') {
            val end = src.indexOf("\\)", i + 2)
            if (end > i + 2) {
                val start = out.length
                out.append(LatexMath.toUnicode(src.substring(i + 2, end)))
                spans += MdSpan(start, out.length, MdInlineStyle.MATH)
                i = end + 2
                continue
            }
        }
        if (c == '$' && (i == 0 || src[i - 1] != '\\')) {
            // 한 줄 안의 디스플레이 수식 $$...$$
            if (src.startsWith("$$", i)) {
                val end = src.indexOf("$$", i + 2)
                if (end > i + 2 && LatexMath.looksLikeMath(src.substring(i + 2, end))) {
                    val start = out.length
                    out.append(LatexMath.toUnicode(src.substring(i + 2, end)))
                    spans += MdSpan(start, out.length, MdInlineStyle.MATH)
                    i = end + 2
                    continue
                }
            }
            val end = LatexMath.inlineMathEnd(src, i)
            if (end > i) {
                val start = out.length
                val body = src.substring(i + 1, end)
                out.append(LatexMath.toUnicode(body))
                spans += MdSpan(start, out.length, MdInlineStyle.MATH)
                i = end + 1
                continue
            }
        }
        // 인라인 코드 `...`
        if (c == '`') {
            val end = src.indexOf('`', i + 1)
            if (end > i + 1) {
                val start = out.length
                out.append(src, i + 1, end)
                spans += MdSpan(start, out.length, MdInlineStyle.CODE)
                i = end + 1
                continue
            }
        }
        // 굵게 **...** (또는 __...__)
        if (i + 1 < src.length && ((c == '*' && src[i + 1] == '*') || (c == '_' && src[i + 1] == '_'))) {
            val marker = src.substring(i, i + 2)
            val end = src.indexOf(marker, i + 2)
            if (end > i + 2) {
                val start = out.length
                parseInlineInto(src.substring(i + 2, end), out, spans)
                if (out.length > start) spans += MdSpan(start, out.length, MdInlineStyle.BOLD)
                i = end + 2
                continue
            }
        }
        // 기울임 *...*
        if (c == '*' && i + 1 < src.length && src[i + 1] != ' ' && src[i + 1] != '*') {
            val end = src.indexOf('*', i + 1)
            if (end > i + 1 && src[end - 1] != ' ') {
                val start = out.length
                parseInlineInto(src.substring(i + 1, end), out, spans)
                if (out.length > start) spans += MdSpan(start, out.length, MdInlineStyle.ITALIC)
                i = end + 1
                continue
            }
        }
        // 출처 번호 [1], [12] — 대괄호는 남기고 강조 스팬만 붙인다
        if (c == '[') {
            var j = i + 1
            while (j < src.length && src[j].isDigit()) j++
            if (j > i + 1 && j < src.length && src[j] == ']') {
                val start = out.length
                out.append(src, i, j + 1)
                spans += MdSpan(start, out.length, MdInlineStyle.CITATION)
                i = j + 1
                continue
            }
        }
        out.append(c)
        i++
    }
}

private fun buildInlineString(inline: MdInline, base: Color): AnnotatedString = buildAnnotatedString {
    append(inline.text)
    val len = inline.text.length
    inline.spans.forEach { sp ->
        val start = sp.start.coerceIn(0, len)
        val end = sp.end.coerceIn(0, len)
        if (end <= start) return@forEach
        val style = when (sp.style) {
            MdInlineStyle.BOLD -> SpanStyle(fontWeight = FontWeight.SemiBold, color = base)
            MdInlineStyle.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic, color = base)
            MdInlineStyle.CODE -> SpanStyle(
                fontFamily = FontFamily.Monospace,
                background = NexusColors.Panel3,
                color = NexusColors.Mist,
                fontSize = 13.sp,
            )
            MdInlineStyle.CITATION -> SpanStyle(color = NexusColors.Accent, fontWeight = FontWeight.SemiBold)
            // 1.0.73 — 수식은 코드/수식 톤의 강조 스타일로
            MdInlineStyle.MATH -> SpanStyle(
                color = NexusColors.Mist,
                background = NexusColors.Panel3.copy(alpha = 0.78f),
                fontWeight = FontWeight.Medium,
            )
        }
        addStyle(style, start, end)
    }
}

/**
 * 채팅 말풍선 본문을 마크다운 + 리치 블록으로 그린다.
 * 1.0.39 — `{boxstart}...{boxend}` · `{quiz_mc}` · `{quiz_sa}` · `{chart}` · `{callout}` · `{steps}` · `{spoiler}` · `{widget}`
 * 블록이 있으면 일반 마크다운 조각과 번갈아 렌더링하고, 없으면 기존처럼 마크다운만 그린다.
 * 파싱 결과는 `remember(text)` 로 캐싱해 스크롤 중 재파싱(렉)을 막는다.
 */
@Composable
fun MarkdownMessage(
    text: String,
    color: Color = NexusColors.Text,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 14.sp,
    lineHeight: TextUnit = 21.5.sp,
) {
    val blocks = remember(text) { RichBlockParser.parse(text) }
    if (blocks.size == 1 && blocks[0] is RichBlock.Text) {
        MarkdownPlain((blocks[0] as RichBlock.Text).text, color, modifier, fontSize, lineHeight)
        return
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEachIndexed { idx, block ->
            androidx.compose.runtime.key(idx, block) {
                if (block is RichBlock.Text) {
                    MarkdownPlain(block.text, color, Modifier.fillMaxWidth(), fontSize, lineHeight)
                } else {
                    RichBlockView(block, color, fontSize, lineHeight)
                }
            }
        }
    }
}

/** 일반 마크다운 블록만 그린다 (리치 블록 내부 본문에서도 재사용) */
@Composable
internal fun MarkdownPlain(
    text: String,
    color: Color = NexusColors.Text,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 14.sp,
    lineHeight: TextUnit = 21.5.sp,
) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            MdBlockView(block, color, fontSize, lineHeight)
        }
    }
}

@Composable
private fun MdBlockView(block: MdBlock, color: Color, baseSize: TextUnit, baseLine: TextUnit) {
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 19.sp
                2 -> 17.sp
                3 -> 15.5.sp
                else -> 14.5.sp
            }
            val weight = if (block.level <= 3) FontWeight.SemiBold else FontWeight.Medium
            val inline = remember(block.text) { parseInlineMarkdown(block.text) }
            val ann = remember(inline, color) { buildInlineString(inline, color) }
            Text(
                ann,
                color = color,
                fontSize = size,
                lineHeight = (size.value * 1.35f).sp,
                fontWeight = weight,
                letterSpacing = (-0.25).sp,
                modifier = Modifier.padding(top = if (block.level == 1) 4.dp else 2.dp),
            )
        }

        is MdBlock.Paragraph -> {
            val inline = remember(block.text) { parseInlineMarkdown(block.text) }
            val ann = remember(inline, color) { buildInlineString(inline, color) }
            Text(
                ann,
                color = color,
                fontSize = baseSize,
                lineHeight = baseLine,
                letterSpacing = (-0.15).sp,
            )
        }

        is MdBlock.ListItem -> {
            val inline = remember(block.text) { parseInlineMarkdown(block.text) }
            val ann = remember(inline, color) { buildInlineString(inline, color) }
            Row(
                Modifier.fillMaxWidth().padding(start = (8 + block.indent * 14).dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    if (block.ordered) "${block.number}." else "•",
                    color = if (block.ordered) NexusColors.Dim else NexusColors.MistDeep,
                    fontSize = baseSize,
                    lineHeight = baseLine,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.width(if (block.ordered) 22.dp else 16.dp),
                )
                Text(
                    ann,
                    color = color,
                    fontSize = baseSize,
                    lineHeight = baseLine,
                    letterSpacing = (-0.15).sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is MdBlock.Quote -> {
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp)
                    .height(IntrinsicSize.Min)
                    .clip(shape)
                    .background(NexusColors.Mist.copy(alpha = 0.06f))
                    .border(0.6.dp, NexusColors.Hairline, shape),
            ) {
                // 왼쪽 강조 바
                Box(Modifier.width(3.dp).fillMaxHeight().background(NexusColors.Mist.copy(alpha = 0.55f)))
                Column(
                    Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    block.lines.forEach { line ->
                        if (line.isBlank()) {
                            Spacer(Modifier.height(2.dp))
                        } else {
                            val inline = remember(line) { parseInlineMarkdown(line) }
                            val ann = remember(inline, color) { buildInlineString(inline, color) }
                            Text(
                                ann,
                                color = color.copy(alpha = 0.92f),
                                fontSize = (baseSize.value - 0.5f).sp,
                                lineHeight = (baseLine.value - 1f).sp,
                                letterSpacing = (-0.12).sp,
                            )
                        }
                    }
                }
            }
        }

        MdBlock.Divider -> Box(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            HorizontalDivider(thickness = 0.7.dp, color = NexusColors.Hairline)
        }

        is MdBlock.MathBlock -> {
            // 1.0.73 — 블록 수식: 부드러운 배경 박스 + 가운데 정렬된 수학 표기
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(shape)
                    .background(NexusColors.Panel3.copy(alpha = 0.72f))
                    .border(0.6.dp, NexusColors.Hairline, shape)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    block.text,
                    color = color,
                    fontSize = (baseSize.value + 1.5f).sp,
                    lineHeight = (baseLine.value + 2.5f).sp,
                    letterSpacing = 0.15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        is MdBlock.Table -> {
            val shape = RoundedCornerShape(10.dp)
            Column(
                Modifier.fillMaxWidth().padding(vertical = 2.dp)
                    .clip(shape)
                    .border(0.6.dp, NexusColors.Hairline, shape),
            ) {
                MdTableRow(block.header, block.aligns, header = true, color = color)
                block.rows.forEach { row ->
                    HorizontalDivider(thickness = 0.5.dp, color = NexusColors.Hairline)
                    MdTableRow(row, block.aligns, header = false, color = color)
                }
            }
        }
    }
}

@Composable
private fun MdTableRow(cells: List<String>, aligns: List<MdAlign>, header: Boolean, color: Color) {
    Row(
        Modifier.fillMaxWidth().then(if (header) Modifier.background(NexusColors.Panel3) else Modifier),
    ) {
        cells.forEachIndexed { idx, cell ->
            val align = aligns.getOrNull(idx) ?: MdAlign.LEFT
            val textColor = if (header) NexusColors.Mist else color.copy(alpha = 0.95f)
            val inline = remember(cell) { parseInlineMarkdown(cell) }
            val ann = remember(inline, header, color) { buildInlineString(inline, textColor) }
            Text(
                ann,
                color = textColor,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                letterSpacing = (-0.1).sp,
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = when (align) {
                    MdAlign.LEFT -> TextAlign.Start
                    MdAlign.CENTER -> TextAlign.Center
                    MdAlign.RIGHT -> TextAlign.End
                },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 7.dp),
            )
        }
    }
}

/**
 * 1.0.73 — LaTeX 수식 → 유니코드 수학 표기 변환기 (순수 Kotlin · 단위 테스트 대상).
 *  - 인라인 수식 `$...$` · `\(...\)` 와 블록 수식 `$$...$$` · `\[...\]` 을 깔끔한 수학 표기로 바꾼다.
 *  - `$10` · `$39.99` · `$1,000` 같은 일반 달러 금액은 수식으로 오인하지 않는다.
 *  - `\frac`(중첩) · `\sqrt`(n제곱근 포함) · 위/아래첨자(유니코드) · 그리스 문자 · 연산/관계 기호 · `\text`/`\mathrm`/`\left`/`\right` 를 처리한다.
 *  - [toSpeech] 는 TTS 가 그대로 읽기 좋은 한국어 구어 표기(분수 → "분의", 루트 → "루트", 곱하기/나누기 등)를 만든다.
 */
object LatexMath {
    private val SUPER = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'i' to 'ⁱ', 'j' to 'ʲ',
        'k' to 'ᵏ', 'l' to 'ˡ', 'm' to 'ᵐ', 'n' to 'ⁿ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ', 'u' to 'ᵘ',
        'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ',
    )
    private val SUB = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '−' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ',
        'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
    )

    private val SYMBOLS: Map<String, String> = mapOf(
        "pm" to "±", "mp" to "∓", "times" to "×", "cdot" to "·", "div" to "÷",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "neq" to "≠", "ne" to "≠",
        "approx" to "≈", "equiv" to "≡", "infty" to "∞", "pi" to "π",
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε",
        "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "omicron" to "ο", "rho" to "ρ", "sigma" to "σ",
        "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "oint" to "∮",
        "rightarrow" to "→", "to" to "→", "longrightarrow" to "→", "leftarrow" to "←", "gets" to "←",
        "leftrightarrow" to "↔", "Rightarrow" to "⇒", "implies" to "⇒", "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "iff" to "⇔",
        "in" to "∈", "notin" to "∉", "ni" to "∋", "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇",
        "cup" to "∪", "cap" to "∩", "emptyset" to "∅", "varnothing" to "∅",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄",
        "degree" to "°", "circ" to "∘", "angle" to "∠", "perp" to "⊥", "parallel" to "∥", "triangle" to "△",
        "therefore" to "∴", "because" to "∵", "prime" to "′", "ldots" to "…", "dots" to "…", "cdots" to "⋯",
        "lt" to "<", "gt" to ">", "vert" to "|", "mid" to "|",
        "quad" to " ", "qquad" to "  ", "space" to " ", "neg" to "¬", "lnot" to "¬", "land" to "∧", "wedge" to "∧",
        "lor" to "∨", "vee" to "∨", "oplus" to "⊕", "otimes" to "⊗", "partial" to "∂", "nabla" to "∇", "hbar" to "ℏ",
        "ell" to "ℓ", "aleph" to "ℵ", "langle" to "⟨", "rangle" to "⟩",
        "lceil" to "⌈", "rceil" to "⌉", "lfloor" to "⌊", "rfloor" to "⌋",
    )

    private val SPEECH_SYMBOLS: Map<String, String> = mapOf(
        "pm" to " 플러스마이너스 ", "mp" to " 마이너스플러스 ", "times" to " 곱하기 ", "cdot" to " 곱하기 ", "div" to " 나누기 ",
        "le" to " 작거나 같다 ", "leq" to " 작거나 같다 ", "ge" to " 크거나 같다 ", "geq" to " 크거나 같다 ",
        "neq" to " 같지 않다 ", "ne" to " 같지 않다 ", "approx" to " 약 ", "equiv" to " 항등 ",
        "infty" to " 무한대 ", "pi" to " 파이 ", "alpha" to " 알파 ", "beta" to " 베타 ", "gamma" to " 감마 ",
        "delta" to " 델타 ", "theta" to " 세타 ", "lambda" to " 람다 ", "mu" to " 뮤 ", "sigma" to " 시그마 ",
        "phi" to " 파이 ", "omega" to " 오메가 ", "Delta" to " 델타 ", "Sigma" to " 시그마 ", "Omega" to " 오메가 ",
        "sum" to " 시그마 ", "prod" to " 프로덕트 ", "int" to " 적분 ", "oint" to " 면적분 ",
        "rightarrow" to " 화살표 ", "to" to " 화살표 ", "Rightarrow" to " 이면 ", "implies" to " 이면 ", "leftarrow" to " 왼쪽 화살표 ",
        "in" to " 포함 ", "subset" to " 부분집합 ", "subseteq" to " 부분집합 ", "forall" to " 모든 ", "exists" to " 존재 ",
        "degree" to " 도 ", "ldots" to " ", "dots" to " ", "cdots" to " ",
    )

    private val FUNCTIONS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
        "log", "ln", "lg", "lim", "max", "min", "sup", "inf", "det", "dim", "exp", "gcd", "mod", "deg", "arg",
    )
    private val TEXT_COMMANDS = setOf(
        "text", "textrm", "textbf", "textit", "mathrm", "mathbf", "mathit", "mathsf", "mathtt",
        "mathcal", "mathbb", "mathfrak", "operatorname", "mbox", "boldsymbol", "bm", "emph",
    )
    private val DELIMITER_SIZERS = setOf(
        "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr", "biggl", "biggr", "Biggl", "Biggr",
    )

    /** LaTeX 수식 하나를 유니코드 수학 표기로 바꾼다 (예: `x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}` → `x = (-b ± √(b² - 4ac)) / 2a`) */
    fun toUnicode(latex: String): String {
        val out = Parser(latex, speech = false).parseAll()
        return out.replace(Regex("[ \\t]+"), " ").replace(Regex(" *\\n *"), "\n").trim()
    }

    /** LaTeX 수식 하나를 TTS 가 자연스럽게 읽도록 한국어 구어 표기로 바꾼다 */
    fun toSpeech(latex: String): String {
        val out = Parser(latex, speech = true).parseAll()
        val spaced = spaceMultiplications(out)
        return spaced.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 글 안에 섞인 수식(`$$...$$` · `\[...\]` · `\(...\)` · `$...$`)만 찾아 변환한다.
     * 달러 금액(`$10`, `$39.99`, `$1,000`)과 이스케이프 `\$` 는 그대로 둔다.
     */
    fun replaceMath(text: String, speech: Boolean = false): String {
        if (text.isEmpty() || (!text.contains('$') && !text.contains("\\(") && !text.contains("\\["))) return text
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text.startsWith("$$", i)) {
                val end = text.indexOf("$$", i + 2)
                if (end > i + 2) {
                    val body = text.substring(i + 2, end)
                    if (body.isNotBlank()) {
                        out.append(render(body, speech))
                        i = end + 2
                        continue
                    }
                }
            }
            if (text.startsWith("\\[", i)) {
                val end = text.indexOf("\\]", i + 2)
                if (end > i + 2) {
                    out.append(render(text.substring(i + 2, end), speech))
                    i = end + 2
                    continue
                }
            }
            if (text.startsWith("\\(", i)) {
                val end = text.indexOf("\\)", i + 2)
                if (end > i + 2) {
                    out.append(render(text.substring(i + 2, end), speech))
                    i = end + 2
                    continue
                }
            }
            if (text[i] == '$' && (i == 0 || text[i - 1] != '\\')) {
                val end = inlineMathEnd(text, i)
                if (end > i) {
                    out.append(render(text.substring(i + 1, end), speech))
                    i = end + 1
                    continue
                }
            }
            out.append(text[i])
            i++
        }
        return out.toString()
    }

    private fun render(body: String, speech: Boolean): String = if (speech) toSpeech(body) else toUnicode(body)

    /**
     * 인라인 `$...$` 수식의 닫는 `$` 위치를 돌려준다 (없으면 -1).
     *  - 여는 `$` 바로 뒤·닫는 `$` 바로 앞에 공백이 있으면 수식이 아니다.
     *  - 내용이 순수 숫자(금액)이거나 수식 신호가 없으면 수식이 아니다 (`$10`, `$39.99` 보호).
     */
    fun inlineMathEnd(src: String, open: Int): Int {
        if (open < 0 || open > src.length - 2 || src[open] != '$') return -1
        if (src[open + 1] == '$' || src[open + 1].isWhitespace()) return -1
        var j = open + 1
        while (j < src.length) {
            val ch = src[j]
            if (ch == '\n' || ch == '\r') return -1
            if (ch == '\\') { j += 2; continue }
            if (ch == '$') {
                if (src[j - 1].isWhitespace()) return -1
                val inner = src.substring(open + 1, j)
                if (!looksLikeMath(inner)) return -1
                return j
            }
            j++
        }
        return -1
    }

    /** 달러 사이 내용이 수식인지: 순수 숫자(금액)는 아니고, 수식 신호(백슬래시·연산자·첨자·그리스 문자·짧은 변수)가 있어야 한다 */
    fun looksLikeMath(inner: String): Boolean {
        val t = inner.trim()
        if (t.isEmpty()) return false
        // $10 · $39.99 · $1,000 같은 금액은 수식이 아니다
        if (Regex("^[0-9][0-9,.]*$").matches(t)) return false
        if (Regex("^[0-9][0-9,.]*\\s*[a-zA-Z%]+$").matches(t) && !t.contains('=')) return false // $10 USD 같은 금액 표기 보호
        if (t.any { it == '\\' || it == '^' || it == '_' || it == '{' || it == '}' || it == '=' || it == '+' || it == '±' || it == '×' || it == '÷' || it == '≤' || it == '≥' || it == '√' }) return true
        if (t.any { it in 'α'..'ω' || it in 'Α'..'Ω' || it == '∑' || it == '∫' }) return true
        if (Regex("^[A-Za-z][A-Za-z0-9]?$").matches(t)) return true // $x$ · $a_1$ 등 짧은 변수
        if (Regex("^[A-Za-z0-9]+\\s*[-+*/]\\s*[A-Za-z0-9]+$").matches(t)) return true // $a-b$ · $2*3$
        return false
    }

    /** TTS 구어 표기: 수식 안의 ASCII 글자 묶음을 한 글자씩 띄운다 (4ac → "4 a c", mc → "m c", 2a → "2 a") */
    private fun spaceMultiplications(s: String): String {
        var out = Regex("([0-9])([A-Za-z])").replace(s, "$1 $2")
        out = Regex("([A-Za-z])([0-9])").replace(out, "$1 $2")
        out = Regex("[A-Za-z]+").replace(out) { m ->
            val w = m.value
            if (w.length <= 1 || w in FUNCTIONS) w else w.toCharArray().joinToString(" ")
        }
        return out
    }

    private class Parser(val src: String, val speech: Boolean) {
        var i = 0

        fun parseAll(): String = parseUntil(stop = null)

        fun parseUntil(stop: Char?): String {
            val sb = StringBuilder()
            while (i < src.length) {
                val c = src[i]
                if (stop != null && c == stop) { i++; return sb.toString() }
                when (c) {
                    '{' -> { i++; sb.append(parseUntil('}')) }
                    '}' -> { i++ }
                    '\\' -> sb.append(parseCommand())
                    '^' -> { i++; val arg = readArg(); sb.append(script(arg, sup = true)) }
                    '_' -> { i++; val arg = readArg(); sb.append(script(arg, sup = false)) }
                    '&' -> { i++; sb.append(' ') }
                    '~' -> { i++; sb.append(' ') }
                    '\n' -> { i++; sb.append(if (speech) ' ' else '\n') }
                    else -> { sb.append(c); i++ }
                }
            }
            return sb.toString()
        }

        fun skipSpaces() { while (i < src.length && src[i] == ' ') i++ }

        fun readArg(): String {
            skipSpaces()
            if (i >= src.length) return ""
            val c = src[i]
            if (c == '{') { i++; return parseUntil('}') }
            if (c == '\\') return parseCommand()
            if (c.isDigit()) {
                val st = i
                while (i < src.length && (src[i].isDigit() || src[i] == '.')) i++
                return src.substring(st, i)
            }
            i++
            return c.toString()
        }

        private fun readRawGroup(): String {
            skipSpaces()
            if (i >= src.length) return ""
            if (src[i] != '{') return readArg()
            i++
            val sb = StringBuilder()
            var depth = 1
            while (i < src.length && depth > 0) {
                val ch = src[i]
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) { i++; break }
                }
                if (depth > 0) sb.append(ch)
                i++
            }
            return sb.toString()
        }

        private fun compound(s: String): Boolean {
            val t = s.trim()
            if (t.isEmpty()) return false
            // + · - · ± · 공백 · 곱셈/나눗셈이 있으면 괄호로 묶는다 (단독 -x 같은 항은 그대로)
            if (t.any { it == '+' || it == '±' || it == '∓' || it == '×' || it == '÷' || it == '·' || it == ' ' }) return true
            val minusIdx = t.indexOf('-')
            if (minusIdx > 0) return true
            return false
        }

        private fun frac(a: String, b: String): String {
            val na = a.trim()
            val nb = b.trim()
            if (speech) return " $nb 분의 $na "
            val anyParen = compound(na) || compound(nb) || na.contains('/') || nb.contains('/')
            val n = if (compound(na) || na.contains('/')) "($na)" else na
            val d = if (compound(nb) || nb.contains('/')) "($nb)" else nb
            return if (anyParen) " $n / $d " else "$n/$d"
        }

        private fun sqrt(root: String, a: String): String {
            val t = a.trim()
            if (speech) return if (root.isBlank()) " 루트 $t " else " ${root.trim()}제곱근 $t "
            val single = t.length == 1 || Regex("^[0-9]+(\\.[0-9]+)?$").matches(t)
            val body = if (single) "√$t" else "√($t)"
            if (root.isBlank()) return body
            val r = if (root.length == 1) script(root, sup = true) else script(root, sup = true)
            return r + body
        }

        private fun script(arg: String, sup: Boolean): String {
            val a = arg.trim()
            if (a.isEmpty()) return ""
            if (speech) {
                if (!sup) return " $a"
                return when (a) {
                    "2" -> " 제곱"
                    "3" -> " 세제곱"
                    else -> " 의 ${a}제곱"
                }
            }
            val map = if (sup) SUPER else SUB
            if (a.all { map.containsKey(it) }) return a.map { map[it] }.joinToString("")
            val mark = if (sup) "^" else "_"
            return if (a.length == 1) "$mark$a" else "$mark($a)"
        }

        fun parseCommand(): String {
            i++ // backslash
            if (i >= src.length) return ""
            val c = src[i]
            if (!c.isLetter()) {
                i++
                return when (c) {
                    '\\' -> if (speech) " " else "\n"
                    ',', ':', ';', ' ', '>', '<' -> " "
                    '!' -> ""
                    '{' -> "{"
                    '}' -> "}"
                    '%' -> "%"
                    '$' -> "$"
                    '_' -> "_"
                    '&' -> "&"
                    '#' -> "#"
                    '|' -> "‖"
                    else -> c.toString()
                }
            }
            val st = i
            while (i < src.length && src[i].isLetter()) i++
            val name = src.substring(st, i)
            if (i < src.length && src[i] == '*') i++
            if (name == "begin" || name == "end") {
                skipSpaces()
                if (i < src.length && src[i] == '{') { i++; while (i < src.length && src[i] != '}') i++; if (i < src.length) i++ }
                return " "
            }
            return when {
                name == "frac" || name == "dfrac" || name == "tfrac" || name == "cfrac" -> {
                    val a = readArg()
                    val b = readArg()
                    frac(a, b)
                }
                name == "sqrt" -> {
                    skipSpaces()
                    var root = ""
                    if (i < src.length && src[i] == '[') { i++; root = parseUntil(']') }
                    val a = readArg()
                    sqrt(root, a)
                }
                name == "left" || name == "right" -> {
                    skipSpaces()
                    if (i < src.length && src[i] == '.') i++
                    ""
                }
                name in DELIMITER_SIZERS -> {
                    skipSpaces()
                    if (i < src.length && src[i] == '.') i++
                    ""
                }
                name == "overline" || name == "bar" -> readArg() + if (speech) "" else "\u0305"
                name == "hat" || name == "widehat" -> readArg() + if (speech) "" else "\u0302"
                name == "vec" -> readArg() + if (speech) "" else "\u20D7"
                name == "underline" -> readArg()
                name == "not" -> {
                    skipSpaces()
                    if (i < src.length && src[i] == '=') { i++; "≠" } else ""
                }
                name in TEXT_COMMANDS -> {
                    if (speech) readRawGroup().replace(' ', ' ') else readRawGroup()
                }
                name in FUNCTIONS -> " $name "
                else -> {
                    val sym = if (speech) (SPEECH_SYMBOLS[name] ?: SYMBOLS[name]) else SYMBOLS[name]
                    sym ?: name
                }
            }
        }
    }
}
