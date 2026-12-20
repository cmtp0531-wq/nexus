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
}

enum class MdInlineStyle { BOLD, ITALIC, CODE, CITATION }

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
