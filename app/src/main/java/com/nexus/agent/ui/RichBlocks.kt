package com.nexus.agent.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nexus.agent.agent.ArtifactShare
import com.nexus.agent.agent.CodingModules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 1.0.39 — 리치 출력 명령어 파서 & 인터랙티브 렌더러.
 *
 * AI 답변 안의 특수 블록을 일반 마크다운 조각과 분리해 전용 카드 UI 로 그린다.
 *  - `{boxstart:제목} ... {boxend}` : 글쓰기/문서 박스 (분량 무제한 · 글자수 · 복사 · TXT 저장)
 *  - `{quiz_mc}질문 | 보기... | 정답번호 | 해설{/quiz_mc}` : 눌러서 푸는 객관식 퀴즈
 *  - `{quiz_sa}질문 | 모범답안 | 힌트·해설{/quiz_sa}` : 직접 입력하는 주관식 퀴즈
 *  - `{chart:bar|line|pie:제목}라벨:값 | ...{/chart}` : 애니메이션 도표
 *  - `{callout:제목}내용{/callout}` : 핵심 요약·팁·주의 강조 박스
 *  - `{steps}항목1 | 항목2{/steps}` : 인터랙티브 체크리스트
 *  - `{spoiler:버튼라벨}숨긴 내용{/spoiler}` : 접이식 힌트/정답
 *  - `{widget:제목}HTML/JS{/widget}` · `{sim:제목}HTML/JS{/sim}` : 채팅 안에 바로 박히는 인터랙티브 시뮬레이션 위젯
 *
 * 파싱은 순수 Kotlin 이라 단위 테스트로 검증한다. 여는 태그만 있고 닫는 태그가 없는 깨진 블록은
 * 앱을 죽이지 않고 일반 텍스트로 안전하게 폴백한다.
 */

data class ChartPoint(val label: String, val value: Float, val display: String, val unit: String = "")

sealed interface RichBlock {
    /** 일반 마크다운 조각 */
    data class Text(val text: String) : RichBlock
    /** `{boxstart:제목} ... {boxend}` — 분량 무제한 문서 박스 */
    data class BoxDoc(val title: String, val body: String) : RichBlock
    /** `{quiz_mc} ... {/quiz_mc}` — 객관식 퀴즈 (answerIndex 는 0-based, -1 이면 정답 미지정) */
    data class QuizMc(val question: String, val options: List<String>, val answerIndex: Int, val explanation: String) : RichBlock
    /** `{quiz_sa} ... {/quiz_sa}` — 주관식/서술형 퀴즈 */
    data class QuizSa(val question: String, val modelAnswer: String, val hint: String) : RichBlock
    /** `{chart:type:제목} ... {/chart}` — 도표 (type: bar | line | pie) */
    data class Chart(val type: String, val title: String, val points: List<ChartPoint>) : RichBlock
    /** `{callout:제목}내용{/callout}` — 강조 박스 */
    data class Callout(val title: String, val body: String) : RichBlock
    /** `{steps}항목1 | 항목2{/steps}` — 체크리스트 */
    data class Steps(val title: String, val items: List<String>) : RichBlock
    /** `{spoiler:라벨}숨긴 내용{/spoiler}` — 접이식 토글 */
    data class Spoiler(val label: String, val body: String) : RichBlock
    /** `{widget:제목}HTML/JS{/widget}` · `{sim:제목}HTML/JS{/sim}` — 인라인 인터랙티브 위젯 */
    data class Widget(val title: String, val source: String) : RichBlock
    /** 1.0.76 `{timeline:제목}연도|사건|설명 ...{/timeline}` — 인터랙티브 타임라인 카드 */
    data class Timeline(val title: String, val items: List<TimelineItem>) : RichBlock
    /** 1.0.76 `{webimage:제목}URL|설명|출처URL ...{/webimage}` — 외부 웹 이미지 참고자료 카드 */
    data class WebImages(val title: String, val items: List<WebImageItem>) : RichBlock
    /** 1.0.76 `{svg:제목}...{/svg}` · `{mermaid:제목}...{/mermaid}` — 벡터 다이어그램 */
    data class Diagram(val kind: String, val title: String, val source: String) : RichBlock
    /** 1.0.76 `{radar:제목}...{/radar}` — 레이더(육각형) 스탯 비교 */
    data class Radar(val title: String, val axes: List<String>, val series: List<RadarSeries>) : RichBlock
    /** 1.0.76 `{gantt:제목}작업|시작일|종료일 ...{/gantt}` — 간트 차트 */
    data class Gantt(val title: String, val tasks: List<GanttTask>, val minDay: Long, val maxDay: Long) : RichBlock
    /** 1.0.76 `{formulagraph:y=...}설명{/formulagraph}` — 수식 + 함수 그래프 */
    data class FormulaGraph(val expr: String, val note: String) : RichBlock
    /** 1.0.76 `{beforeafter:제목}Before|||After{/beforeafter}` — 전후 비교 */
    data class BeforeAfter(val title: String, val before: String, val after: String) : RichBlock
    /** 1.0.76 `{infographic:제목}숫자|라벨|설명 ...{/infographic}` — 인포그래픽 요약 카드 */
    data class Infographic(val title: String, val stats: List<InfoStat>, val summary: String) : RichBlock
}

data class TimelineItem(val time: String, val title: String, val desc: String = "")
data class WebImageItem(val url: String, val caption: String = "", val source: String = "")
data class RadarPoint(val axis: String, val value: Float)
data class RadarSeries(val name: String, val points: List<RadarPoint>)
data class GanttTask(val name: String, val startDay: Long, val endDay: Long)
data class InfoStat(val value: String, val label: String, val desc: String = "")

/** 1.0.76 — 타임라인 · 웹 이미지 · SVG/Mermaid · 레이더 · 간트 · 수식 그래프 · 전후 비교 · 인포그래픽 파서 (순수 Kotlin) */
object RichWidgetParser {

    /** 외부 이미지 URL 은 http(s) 만 허용 (javascript: · data: 차단) */
    fun safeHttpUrl(raw: String): String? {
        val t = raw.trim().trim('<', '>').trim('"', '\'')
        if (t.contains("javascript:", true) || t.startsWith("data:", true)) return null
        return if (Regex("^https?://[^\\s]+$", RegexOption.IGNORE_CASE).matches(t)) t else null
    }

    private fun sortKey(time: String): Int = Regex("\\d{3,4}").find(time)?.value?.toIntOrNull() ?: Int.MAX_VALUE

    fun parseTimeline(args: String, body: String): RichBlock.Timeline? {
        val lines = body.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val items = lines.mapNotNull { line ->
            val p = line.split('|').map { it.trim() }
            if (p.size < 2 || p[0].isBlank() || p[1].isBlank()) null
            else TimelineItem(p[0], p[1], p.getOrElse(2) { "" })
        }.sortedBy { sortKey(it.time) }
        if (items.isEmpty()) return null
        return RichBlock.Timeline(args.ifBlank { "타임라인" }, items)
    }

    fun parseWebImages(args: String, body: String): RichBlock.WebImages? {
        val items = body.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { line ->
            val p = line.split('|').map { it.trim() }
            val url = safeHttpUrl(p[0]) ?: return@mapNotNull null
            WebImageItem(url, p.getOrElse(1) { "" }, p.getOrElse(2) { "" }.let { safeHttpUrl(it) ?: "" })
        }
        if (items.isEmpty()) return null
        return RichBlock.WebImages(args.ifBlank { "참고 이미지" }, items)
    }

    fun parseDiagram(tag: String, args: String, body: String): RichBlock.Diagram? {
        val src = RichBlockParser.stripCodeFence(body).trim()
        if (src.isBlank()) return null
        val kind = if (tag.equals("svg", true)) "svg" else "mermaid"
        if (kind == "svg" && !src.contains("<svg", true)) return null
        return RichBlock.Diagram(kind, args.ifBlank { if (kind == "svg") "다이어그램" else "관계도" }, src)
    }

    fun parseRadar(args: String, body: String): RichBlock.Radar? {
        val lines = body.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val series = lines.mapIndexedNotNull { idx, line ->
            val p = line.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            if (p.isEmpty()) return@mapIndexedNotNull null
            val firstHasColon = p[0].contains(':') || p[0].contains('：')
            val name = if (!firstHasColon && p.size >= 2) p[0] else if (lines.size == 1) "값" else "S" + (idx + 1)
            val toks = if (!firstHasColon && p.size >= 2) p.drop(1) else p
            val pts = toks.mapNotNull { t ->
                val i = maxOf(t.lastIndexOf(':'), t.lastIndexOf('：'))
                if (i <= 0) return@mapNotNull null
                val v = t.substring(i + 1).trim().toFloatOrNull() ?: return@mapNotNull null
                RadarPoint(t.substring(0, i).trim(), v)
            }
            if (pts.isEmpty()) null else RadarSeries(name, pts)
        }
        if (series.isEmpty()) return null
        val axes = series.flatMap { it.points.map { p -> p.axis } }.distinct()
        if (axes.size < 3) return null
        return RichBlock.Radar(args.ifBlank { "레이더 비교" }, axes, series)
    }

    private fun parseDay(s: String): Long? {
        val t = s.trim()
        t.toLongOrNull()?.let { return it }
        return runCatching { java.time.LocalDate.parse(t).toEpochDay() }.getOrNull()
            ?: Regex("(\\d{4})[./-](\\d{1,2})[./-](\\d{1,2})").matchEntire(t)?.let { m ->
                runCatching { java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()).toEpochDay() }.getOrNull()
            }
    }

    fun parseGantt(args: String, body: String): RichBlock.Gantt? {
        val tasks = body.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { line ->
            val p = line.split('|').map { it.trim() }
            if (p.size < 3) return@mapNotNull null
            val s = parseDay(p[1]) ?: return@mapNotNull null
            val e = parseDay(p[2]) ?: return@mapNotNull null
            GanttTask(p[0], minOf(s, e), maxOf(s, e))
        }
        if (tasks.isEmpty()) return null
        return RichBlock.Gantt(args.ifBlank { "일정표" }, tasks, tasks.minOf { it.startDay }, tasks.maxOf { it.endDay })
    }

    fun parseFormulaGraph(args: String, body: String): RichBlock.FormulaGraph? {
        val raw = args.trim()
        if (raw.isBlank()) return null
        val expr = raw.substringAfter('=', raw).trim()
        if (expr.isBlank()) return null
        return RichBlock.FormulaGraph(expr, body.trim().ifBlank { "함수 그래프" })
    }

    fun parseBeforeAfter(args: String, body: String): RichBlock.BeforeAfter? {
        val b = body.replace("\r\n", "\n")
        val sep = when {
            b.contains("|||") -> "|||"
            b.contains("\n===\n") -> "\n===\n"
            b.contains("\n---\n") -> "\n---\n"
            else -> null
        } ?: return null
        val parts = b.split(sep, limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return RichBlock.BeforeAfter(args.ifBlank { "Before / After" }, parts[0].trim(), parts[1].trim())
    }

    fun parseInfographic(args: String, body: String): RichBlock.Infographic? {
        val lines = body.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        var summary = ""
        val stats = lines.mapNotNull { line ->
            if (Regex("^(?:한줄 ?)?요약\\s*[:：]", RegexOption.IGNORE_CASE).containsMatchIn(line)) {
                summary = line.substringAfter(':').substringAfter('：').trim(); return@mapNotNull null
            }
            val p = line.split('|').map { it.trim() }
            if (p.size < 2 || p[0].isBlank() || p[1].isBlank()) return@mapNotNull null
            InfoStat(p[0], p[1], p.getOrElse(2) { "" })
        }
        if (stats.isEmpty()) return null
        return RichBlock.Infographic(args.ifBlank { "핵심 요약" }, stats, summary)
    }
}

/**
 * 1.0.129 — `{boxstart:…}` 문서 박스로 감쌀지 판단하는 순수 정책 (단위 테스트 대상).
 *  짧은 계획·할 일 메모(250자 이하 + 단계/불릿 구조)까지 TXT 저장 파일 카드로 감싸던 오발동을 막는다.
 *  실제 긴 글(여러 문단의 글·보고서·소설 등)은 기존대로 BoxDoc 카드로 보여 준다.
 */
object RichBlockPolicy {
    const val SHORT_PLAN_MAX_CHARS = 250
    private val numbered = Regex("^\\d+[.)]")

    fun isShortPlanBox(title: String, body: String): Boolean {
        val b = body.trim()
        if (b.length !in 1..SHORT_PLAN_MAX_CHARS) return false
        if (b.contains("```")) return false
        val lines = b.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size < 2) return false
        val planMark = b.contains("단계") || b.contains("타임라인") || b.contains("계획") ||
            lines.any { it.startsWith("•") || it.startsWith("- ") || it.startsWith("· ") || numbered.containsMatchIn(it) }
        return planMark
    }
}

object RichBlockParser {

    private val OPEN = Regex(
        "\\{\\s*(boxstart|quiz_mc|quiz_sa|chart|callout|steps|spoiler|widget|sim|timeline|webimage|svg|mermaid|radar|gantt|formulagraph|beforeafter|infographic)(?:\\s*:\\s*([^}]*))?\\}",
        RegexOption.IGNORE_CASE,
    )
    private val BOX_END = Regex("\\{\\s*(?:boxend|/\\s*boxstart)\\s*\\}", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex(
        "\\{\\s*/?\\s*(?:boxstart|boxend|quiz_mc|quiz_sa|chart|callout|steps|spoiler|widget|sim|timeline|webimage|svg|mermaid|radar|gantt|formulagraph|beforeafter|infographic)(?:\\s*:[^}]*)?\\}",
        RegexOption.IGNORE_CASE,
    )

    private fun closeRegex(tag: String): Regex = when (tag) {
        "boxstart" -> BOX_END
        "sim" -> Regex("\\{\\s*/\\s*(?:sim|widget)\\s*\\}", RegexOption.IGNORE_CASE)
        else -> Regex("\\{\\s*/\\s*$tag\\s*\\}", RegexOption.IGNORE_CASE)
    }

    /** 텍스트에 리치 블록 명령어가 하나라도 있는지 (타이핑 모션을 끄고 바로 리치 렌더링할지 판단) */
    fun hasRichContent(text: String): Boolean = OPEN.containsMatchIn(stripStrayBoxMarkers(text))

    /** 1.0.101 — `{boxstart:…}` · `{boxend}` · `{/boxstart}` 박스 마커 스캔용 (제목은 줄바꿈 전까지) */
    private val BOX_MARKER_SCAN = Regex(
        "\\{\\s*(boxstart|boxend|/\\s*boxstart)\\s*(?::\\s*([^}\\n]*))?\\}",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 1.0.101 — 짝이 맞지 않거나 닫히지 않은 `{boxstart:제목}` · `{boxend}` 마커가 말풍선에 원문 그대로 새지 않게 정리한다.
     *  - 정상적으로 여닫힌 `{boxstart:제목} ... {boxend}` (또는 `{/boxstart}`) 쌍은 그대로 둔다 → 기존 BoxDoc 렌더 유지.
     *  - 닫히지 않은 `{boxstart:제목}` 은 마커만 지우고 안의 글은 남긴다.
     *  - 짝 없는 `{boxend}` · `{/boxstart}` 는 지운다.
     */
    fun stripStrayBoxMarkers(raw: String): String {
        if (raw.isEmpty()) return raw
        if (!raw.contains("boxstart", true) && !raw.contains("boxend", true)) return raw
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val matches = BOX_MARKER_SCAN.findAll(text).toList()
        if (matches.isEmpty()) return raw
        // 정상 쌍 판별: boxstart 는 뒤에 오는 가장 가까운 boxend 와, boxend 는 앞의 boxstart 와 연결한다
        val paired = BooleanArray(matches.size)
        var i = 0
        while (i < matches.size) {
            val kind = matches[i].groupValues[1].lowercase()
            if (kind == "boxstart") {
                var j = i + 1
                while (j < matches.size && matches[j].groupValues[1].lowercase() == "boxstart") j++
                if (j < matches.size) {
                    paired[i] = true
                    paired[j] = true
                    i = j + 1
                    continue
                }
            }
            i++
        }
        if (paired.all { it }) return raw
        val sb = StringBuilder()
        var last = 0
        for ((idx, m) in matches.withIndex()) {
            if (paired[idx]) continue
            sb.append(text, last, m.range.first)
            last = m.range.last + 1
        }
        sb.append(text, last, text.length)
        // 마커가 있던 자리에 남은 빈 줄·앞뒤 줄바꿈만 정리한다 (본문 글은 그대로)
        return sb.toString()
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim('\n')
    }

    /** 일반 마크다운과 리치 블록을 순서대로 분리한다. 깨진/미완성 태그는 일반 텍스트로 폴백. */
    fun parse(raw: String): List<RichBlock> {
        // 1.0.101 — 닫히지 않은 `{boxstart:…}` · 짝 없는 `{boxend}` 마커는 렌더 전에 지운다 (원문 누출 방지)
        val text = stripStrayBoxMarkers(raw).replace("\r\n", "\n").replace('\r', '\n')
        val out = mutableListOf<RichBlock>()
        var cursor = 0
        while (cursor < text.length) {
            val m = OPEN.find(text, cursor) ?: break
            val tag = m.groupValues[1].lowercase()
            val args = m.groupValues[2].trim()
            val close = closeRegex(tag).find(text, m.range.last + 1)
            if (close == null) {
                // 닫는 태그가 아직 안 왔거나 깨진 경우: 여는 태그부터 끝까지 일반 텍스트로 안전 폴백
                break
            }
            val before = text.substring(cursor, m.range.first)
            if (before.isNotBlank()) out += RichBlock.Text(before.trim())
            val body = text.substring(m.range.last + 1, close.range.first)
            val block: RichBlock? = when (tag) {
                // 1.0.129 — 짧은 계획·메모 {boxstart} 는 BoxDoc(TXT 저장 카드)로 만들지 않고 일반 본문(Text)으로 보여 준다
                "boxstart" -> if (RichBlockPolicy.isShortPlanBox(args, body)) null else RichBlock.BoxDoc(args.ifBlank { "작성 문서" }, body.trim())
                "quiz_mc" -> parseQuizMc(body)
                "quiz_sa" -> parseQuizSa(body)
                "chart" -> parseChart(args, body)
                "callout" -> RichBlock.Callout(args.ifBlank { "핵심" }, body.trim())
                "steps" -> parseSteps(args, body)
                "spoiler" -> RichBlock.Spoiler(args.ifBlank { "보기" }, body.trim())
                "widget", "sim" -> parseWidget(args, body)
                "timeline" -> RichWidgetParser.parseTimeline(args, body)
                "webimage" -> RichWidgetParser.parseWebImages(args, body)
                "svg", "mermaid" -> RichWidgetParser.parseDiagram(tag, args, body)
                "radar" -> RichWidgetParser.parseRadar(args, body)
                "gantt" -> RichWidgetParser.parseGantt(args, body)
                "formulagraph" -> RichWidgetParser.parseFormulaGraph(args, body)
                "beforeafter" -> RichWidgetParser.parseBeforeAfter(args, body)
                "infographic" -> RichWidgetParser.parseInfographic(args, body)
                else -> null
            }
            if (block != null) {
                out += block
            } else if (tag == "boxstart" && RichBlockPolicy.isShortPlanBox(args, body)) {
                // 1.0.129 — 짧은 계획 메모는 TXT 저장 카드 대신 일반 본문으로 보여 준다
                out += RichBlock.Text(body.trim())
            } else {
                out += RichBlock.Text(text.substring(m.range.first, close.range.last + 1))
            }
            cursor = close.range.last + 1
        }
        if (cursor < text.length) {
            val tail = text.substring(cursor)
            if (tail.isNotBlank()) out += RichBlock.Text(tail.trim())
        }
        if (out.isEmpty()) out += RichBlock.Text(text.trim())
        return out
    }

    /** 한 줄/파이프 구분 공통 토큰화 */
    private fun splitTokens(body: String): List<String> =
        body.replace("\r\n", "\n").split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    private val ANSWER_TOKEN = Regex("^(?:정답|답|answer)?\\s*[:：]?\\s*(\\d{1,2})\\s*번?$", RegexOption.IGNORE_CASE)

    private fun parseAnswerNumber(token: String): Int? =
        ANSWER_TOKEN.matchEntire(token.trim())?.groupValues?.get(1)?.toIntOrNull()

    private val OPTION_PREFIX = Regex("^\\s*(?:[①②③④⑤⑥⑦⑧⑨⑩]|[A-Ea-e][.)]|\\d{1,2}[.)]|[-*•])\\s*")

    private fun cleanOption(s: String): String = s.replace(OPTION_PREFIX, "").trim().ifEmpty { s.trim() }

    /** `질문 | 보기1 | 보기2 | ... | 정답번호 | 해설` (파이프/줄바꿈 모두 허용) */
    fun parseQuizMc(body: String): RichBlock.QuizMc? {
        val tokens = splitTokens(body)
        if (tokens.size < 3) return null
        val question = tokens[0]
        var ansPos = -1
        var ansVal = -1
        for (i in 2 until tokens.size) {
            val v = parseAnswerNumber(tokens[i])
            // 보기 개수(i-1) 안에 드는 번호만 정답으로 인정한다 (보기가 숫자인 경우와 구분)
            if (v != null && v in 1..(i - 1)) { ansPos = i; ansVal = v; break }
        }
        if (ansPos < 0) {
            val opts = tokens.drop(1).map { cleanOption(it) }
            return RichBlock.QuizMc(question, opts, -1, "")
        }
        val options = tokens.subList(1, ansPos).map { cleanOption(it) }
        val explanation = tokens.drop(ansPos + 1).joinToString("\n").trim()
        val idx = if (ansVal in 1..options.size) ansVal - 1 else -1
        return RichBlock.QuizMc(question, options, idx, explanation)
    }

    /** `질문 | 모범답안 | 힌트·해설` */
    fun parseQuizSa(body: String): RichBlock.QuizSa? {
        val tokens = splitTokens(body)
        if (tokens.isEmpty()) return null
        val question = tokens[0]
        val model = tokens.getOrElse(1) { "" }
        val hint = tokens.drop(2).joinToString("\n").trim()
        return RichBlock.QuizSa(question, model, hint)
    }

    /** `라벨:값` 토큰에서 숫자와 단위를 뽑는다 (예: "1,234명" → 1234f / "45%" → 45f) */
    private val NUMBER_TOKEN = Regex("-?[\\d,]+(?:\\.\\d+)?")

    fun parseChartPoint(entry: String): ChartPoint? {
        val t = entry.trim()
        if (t.isEmpty()) return null
        val idx = maxOf(t.lastIndexOf(':'), t.lastIndexOf('：'))
        if (idx <= 0 || idx >= t.length - 1) return null
        val label = t.substring(0, idx).trim()
        val valuePart = t.substring(idx + 1).trim()
        val m = NUMBER_TOKEN.find(valuePart) ?: return null
        val num = m.value.replace(",", "").toFloatOrNull() ?: return null
        val unit = (valuePart.substring(0, m.range.first) + valuePart.substring(m.range.last + 1)).trim()
        return ChartPoint(label = label.ifBlank { "항목" }, value = num, display = valuePart, unit = unit)
    }

    /** `{chart:bar|line|pie:제목}` — type 이 없거나 이상하면 bar */
    fun parseChart(args: String, body: String): RichBlock.Chart? {
        val a = args.trim()
        val sep = a.indexOf(':')
        val typeCand = if (sep > 0) a.substring(0, sep).trim().lowercase() else ""
        val type = if (typeCand in listOf("bar", "line", "pie")) typeCand else "bar"
        val title = when {
            sep > 0 && typeCand in listOf("bar", "line", "pie") -> a.substring(sep + 1).trim()
            else -> a
        }.ifBlank { "도표" }
        val points = body.replace("\r\n", "\n").split('|', '\n').mapNotNull { parseChartPoint(it) }
        if (points.isEmpty()) return null
        return RichBlock.Chart(type, title, points)
    }

    private val STEP_PREFIX = Regex("^\\s*(?:[-*•]|\\d{1,2}[.)]|☐|□|\\[\\s?])\\s*")

    private fun parseSteps(args: String, body: String): RichBlock.Steps {
        val items = body.replace("\r\n", "\n").split('|', '\n')
            .map { it.replace(STEP_PREFIX, "").trim() }
            .filter { it.isNotEmpty() }
        return RichBlock.Steps(args.ifBlank { "체크리스트" }, items)
    }

    /** 위젯 본문에 ```html 코드 펜스가 섞여 있으면 벗겨 낸다 */
    fun stripCodeFence(src: String): String {
        var t = src.trim()
        if (!t.startsWith("```")) return t
        val firstNl = t.indexOf('\n')
        if (firstNl < 0) return t.removePrefix("```").trim()
        t = t.substring(firstNl + 1)
        val end = t.lastIndexOf("```")
        if (end >= 0) t = t.substring(0, end)
        return t.trim()
    }

    fun parseWidget(args: String, body: String): RichBlock.Widget? {
        val src = stripCodeFence(body)
        if (src.isBlank()) return null
        return RichBlock.Widget(args.ifBlank { "인터랙티브 시뮬레이션" }, src)
    }

    /** 긴 문서 박스의 접기 미리보기: 줄바꿈 경계에서 자연스럽게 자른다 (한 글자도 잃지 않게 펼치기 제공) */
    fun previewText(body: String, limit: Int): String {
        if (body.length <= limit) return body
        val slice = body.substring(0, limit)
        val nl = slice.lastIndexOf('\n')
        val cut = if (nl >= limit * 6 / 10) nl else limit
        return body.substring(0, cut).trimEnd()
    }

    private fun normalizeAnswer(s: String): String =
        s.lowercase().replace(Regex("[\\s\\p{Punct}~·…]+"), "").trim()

    /** 주관식 답이 모범답안과 사실상 같은지 (관대한 비교) */
    fun subjectiveMatches(input: String, modelAnswer: String): Boolean {
        val a = normalizeAnswer(input)
        val b = normalizeAnswer(modelAnswer)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if (a.length >= 2 && (b.contains(a) || a.contains(b))) return true
        return false
    }

    /** 블록 하나를 음성(TTS)으로 읽을 짧은 문장 — 테스트용 순수 함수 */
    fun describeForVoice(block: RichBlock): String = when (block) {
        is RichBlock.Text -> block.text
        is RichBlock.BoxDoc -> block.body
        is RichBlock.QuizMc -> block.question
        is RichBlock.QuizSa -> block.question
        is RichBlock.Chart -> block.title + ". " + block.points.joinToString(", ") { "${it.label} ${it.display}" }
        is RichBlock.Callout -> block.title + ". " + block.body
        is RichBlock.Steps -> block.items.joinToString(", ")
        is RichBlock.Spoiler -> block.body
        is RichBlock.Widget -> block.title + ": 화면에서 직접 조작해 볼 수 있어요."
        is RichBlock.Timeline -> block.title + ". " + block.items.joinToString(", ") { it.time + " " + it.title }
        is RichBlock.WebImages -> block.title + ": 참고 이미지 " + block.items.size + "개"
        is RichBlock.Diagram -> block.title + ": " + (if (block.kind == "svg") "다이어그램" else "관계도")
        is RichBlock.Radar -> block.title + ". " + block.series.joinToString(", ") { it.name + " " + it.points.joinToString(" ") { p -> p.axis + " " + p.value } }
        is RichBlock.Gantt -> block.title + ". " + block.tasks.joinToString(", ") { it.name }
        is RichBlock.FormulaGraph -> "y = " + block.expr + ". " + block.note
        is RichBlock.BeforeAfter -> block.title + ". 수정 전 " + block.before.take(40) + " 수정 후 " + block.after.take(40)
        is RichBlock.Infographic -> block.title + ". " + block.stats.joinToString(", ") { it.value + " " + it.label } + (if (block.summary.isNotBlank()) ". " + block.summary else "")
    }
}

// ─────────────────────────── 렌더링 ───────────────────────────

private val richShape = RoundedCornerShape(18.dp)

/** 1.0.103 — Apple Liquid Glass 카드 서피스 (다크/라이트 현재 팔레트를 그대로 따라서 가독성 유지) */
@Composable
private fun richCard(modifier: Modifier = Modifier): Modifier = modifier
    .fillMaxWidth()
    .padding(vertical = 2.dp)
    .noxGlassSurface(richShape)

@Composable
fun RichBlockView(block: RichBlock, color: Color, baseSize: TextUnit = 14.sp, baseLine: TextUnit = 21.5.sp) {
    when (block) {
        is RichBlock.Text -> MarkdownPlain(block.text, color = color, fontSize = baseSize, lineHeight = baseLine)
        is RichBlock.BoxDoc -> BoxDocView(block, baseSize, baseLine)
        is RichBlock.QuizMc -> QuizMcView(block)
        is RichBlock.QuizSa -> QuizSaView(block)
        is RichBlock.Chart -> ChartView(block)
        is RichBlock.Callout -> CalloutView(block, baseSize, baseLine)
        is RichBlock.Steps -> StepsView(block)
        is RichBlock.Spoiler -> SpoilerView(block, baseSize, baseLine)
        is RichBlock.Widget -> InlineWidgetBlock(block)
        is RichBlock.Timeline -> TimelineView(block)
        is RichBlock.WebImages -> WebImagesView(block)
        is RichBlock.Diagram -> DiagramView(block)
        is RichBlock.Radar -> RadarView(block)
        is RichBlock.Gantt -> GanttView(block)
        is RichBlock.FormulaGraph -> FormulaGraphView(block)
        is RichBlock.BeforeAfter -> BeforeAfterView(block)
        is RichBlock.Infographic -> InfographicView(block)
    }
}

// ── {boxstart} ... {boxend} : 분량 무제한 문서 박스 ──

@Composable
private fun BoxDocView(b: RichBlock.BoxDoc, baseSize: TextUnit, baseLine: TextUnit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val long = b.body.length > BOX_COLLAPSE_CHARS
    var expanded by remember(b) { mutableStateOf(!long) }
    val preview = remember(b.body) { RichBlockParser.previewText(b.body, BOX_COLLAPSE_CHARS) }
    val shown = if (expanded) b.body else preview

    Column(richCard().animateContentSize(NexusMotion.springSnappy())) {
        // 문서 박스 상단 바: 제목 · 글자수 · 복사 · TXT 저장
        Row(
            Modifier.fillMaxWidth().background(NexusColors.Panel2).padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.DOC, NexusColors.Mist, size = 14.dp)
            Spacer(Modifier.width(7.dp))
            Text(
                b.title, color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text("${b.body.length}자", color = NexusColors.Dim, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 6.dp))
            ClaudeButton("복사", {
                runCatching {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText(b.title, b.body))
                    Toast.makeText(context, "문서 전체를 복사했어요", Toast.LENGTH_SHORT).show()
                }
            }, compact = true, glyph = Glyph.COPY)
            Spacer(Modifier.width(4.dp))
            ClaudeButton("TXT 저장", {
                scope.launch {
                    val safe = b.title.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(40).ifBlank { "NOX-문서" }
                    val fileName = if (safe.endsWith(".txt", ignoreCase = true)) safe else "$safe.txt"
                    val msg = withContext(Dispatchers.IO) { ArtifactShare.saveToDownloads(context, fileName, b.body) }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }, compact = true, glyph = Glyph.DOWNLOAD)
        }
        // 본문: maxLines·heightIn 제한 없음 — 책 한 권 분량도 한 글자도 잘리지 않게 표시
        SelectionContainer {
            MarkdownPlain(
                shown,
                color = NexusColors.Text.copy(alpha = 0.95f),
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                fontSize = baseSize,
                lineHeight = baseLine,
            )
        }
        if (long) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                GlyphIcon(if (expanded) Glyph.CHEVRON else Glyph.DOWN, NexusColors.Mist, size = 12.dp, modifier = Modifier.rotate(if (expanded) -90f else 0f))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (expanded) "접기" else "전체 펼치기 · 남은 ${b.body.length - preview.length}자",
                    color = NexusColors.Mist, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

const val BOX_COLLAPSE_CHARS = 2500

// ── {quiz_mc} ... {/quiz_mc} : 객관식 퀴즈 ──

@Composable
private fun QuizMcView(b: RichBlock.QuizMc) {
    var selected by remember(b) { mutableStateOf(-1) }
    val gradable = b.answerIndex in b.options.indices
    val answered = selected >= 0
    val isCorrect = gradable && selected == b.answerIndex
    val pulse = remember(b) { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected >= 0) {
            pulse.snapTo(0.95f)
            pulse.animateTo(1f, NexusMotion.springBouncy())
        }
    }
    Column(richCard().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge("객관식", NexusColors.Accent)
            if (answered && gradable) {
                Badge(if (isCorrect) "정답!" else "오답", if (isCorrect) NexusColors.Green else NexusColors.Red)
            }
            Spacer(Modifier.weight(1f))
            Text("${b.options.size}지선다", color = NexusColors.Faint, fontSize = 11.sp)
        }
        Spacer(Modifier.height(9.dp))
        Text(b.question, color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp, letterSpacing = (-0.15).sp)
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            b.options.forEachIndexed { idx, opt ->
                val picked = selected == idx
                val correct = answered && gradable && idx == b.answerIndex
                val wrong = picked && answered && gradable && !correct
                val shape = RoundedCornerShape(11.dp)
                val bg by animateColorAsState(
                    when {
                        correct -> NexusColors.Green.copy(alpha = 0.16f)
                        wrong -> NexusColors.Red.copy(alpha = 0.16f)
                        picked -> NexusColors.Panel3
                        else -> NexusColors.Panel2
                    },
                    NexusMotion.easeOut(220), label = "quizOptBg",
                )
                val border by animateColorAsState(
                    when {
                        correct -> NexusColors.Green
                        wrong -> NexusColors.Red
                        else -> NexusColors.Hairline
                    },
                    NexusMotion.easeOut(220), label = "quizOptBorder",
                )
                Row(
                    Modifier.fillMaxWidth()
                        .scale(if (picked) pulse.value else 1f)
                        .clip(shape).background(bg)
                        .border(if (picked || correct) 1.dp else 0.6.dp, border, shape)
                        .clickable(enabled = selected < 0) { selected = idx }
                        .padding(horizontal = 11.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape)
                            .background(if (correct) NexusColors.Green else if (wrong) NexusColors.Red else NexusColors.Panel3),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${idx + 1}", color = if (correct || wrong) NexusColors.OnMist else NexusColors.Dim,
                            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(opt, color = NexusColors.Text, fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                    if (correct) GlyphIcon(Glyph.CHECK, NexusColors.Green, size = 14.dp)
                    else if (wrong) GlyphIcon(Glyph.CLOSE, NexusColors.Red, size = 14.dp)
                }
            }
        }
        AnimatedVisibility(
            visible = answered,
            enter = expandVertically(NexusMotion.springLowBouncy()) + fadeIn(NexusMotion.easeOut(220)),
            exit = shrinkVertically(NexusMotion.springSnappy()) + fadeOut(tween(140)),
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (gradable) {
                    Text(
                        if (isCorrect) "정답이에요!" else "아쉬워요 · 정답은 ${b.answerIndex + 1}번",
                        color = if (isCorrect) NexusColors.Green else NexusColors.Red,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                if (b.explanation.isNotBlank()) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2).padding(11.dp),
                    ) {
                        Text("해설", color = NexusColors.Mist, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        MarkdownPlain(b.explanation, color = NexusColors.Text.copy(alpha = 0.92f), fontSize = 13.sp, lineHeight = 19.5.sp)
                    }
                }
                Row {
                    ClaudeButton("다시 풀기", { selected = -1 }, compact = true, glyph = Glyph.REFRESH)
                }
            }
        }
    }
}

// ── {quiz_sa} ... {/quiz_sa} : 주관식/서술형 퀴즈 ──

@Composable
private fun QuizSaView(b: RichBlock.QuizSa) {
    var input by remember(b) { mutableStateOf("") }
    var showHint by remember(b) { mutableStateOf(false) }
    var revealed by remember(b) { mutableStateOf(false) }
    val matches = RichBlockParser.subjectiveMatches(input, b.modelAnswer)
    Column(richCard().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge("주관식", NexusColors.Cyan)
            if (revealed) Badge(if (matches) "정확해요!" else "비교해 보세요", if (matches) NexusColors.Green else NexusColors.Amber)
        }
        Spacer(Modifier.height(9.dp))
        Text(b.question, color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp, letterSpacing = (-0.15).sp)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = input,
            onValueChange = { input = it.take(2000) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("답을 직접 적어 보세요", fontSize = 13.sp) },
            textStyle = TextStyle(color = NexusColors.Text, fontSize = 13.5.sp, lineHeight = 20.sp),
            shape = RoundedCornerShape(11.dp),
            colors = claudeFieldColors(),
            minLines = 2,
            maxLines = 6,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            ClaudeButton("힌트 보기", { showHint = !showHint }, compact = true, glyph = Glyph.SPARKLE, primary = showHint)
            ClaudeButton("정답 확인", { revealed = !revealed }, compact = true, glyph = Glyph.CHECK, primary = !revealed, enabled = input.isNotBlank() || revealed)
            if (revealed) ClaudeButton("다시 쓰기", {
                input = ""; revealed = false; showHint = false
            }, compact = true, glyph = Glyph.REFRESH)
        }
        AnimatedVisibility(
            visible = showHint && b.hint.isNotBlank(),
            enter = expandVertically(NexusMotion.springLowBouncy()) + fadeIn(NexusMotion.easeOut(220)),
            exit = shrinkVertically(NexusMotion.springSnappy()) + fadeOut(tween(140)),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(top = 9.dp).clip(RoundedCornerShape(10.dp))
                    .background(NexusColors.Amber.copy(alpha = 0.10f)).border(0.6.dp, NexusColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(11.dp),
            ) {
                Text("힌트", color = NexusColors.Amber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                MarkdownPlain(b.hint, color = NexusColors.Text.copy(alpha = 0.92f), fontSize = 13.sp, lineHeight = 19.5.sp)
            }
        }
        AnimatedVisibility(
            visible = revealed,
            enter = expandVertically(NexusMotion.springLowBouncy()) + fadeIn(NexusMotion.easeOut(220)),
            exit = shrinkVertically(NexusMotion.springSnappy()) + fadeOut(tween(140)),
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 9.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2).padding(11.dp),
                    ) {
                        Text("내 답", color = NexusColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(input.ifBlank { "(비움)" }, color = NexusColors.Text, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                            .background(NexusColors.Green.copy(alpha = 0.10f)).border(0.6.dp, NexusColors.Green.copy(alpha = 0.35f), RoundedCornerShape(10.dp)).padding(11.dp),
                    ) {
                        Text("모범답안", color = NexusColors.Green, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        MarkdownPlain(b.modelAnswer.ifBlank { "(모범답안 없음)" }, color = NexusColors.Text, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                }
                if (b.hint.isNotBlank() && !showHint) {
                    Text("힌트·해설은 [힌트 보기]에서 더 볼 수 있어요.", color = NexusColors.Faint, fontSize = 11.5.sp)
                }
            }
        }
    }
}

// ── {chart:type:제목} ... {/chart} : 도표 ──

@Composable
private fun ChartView(b: RichBlock.Chart) {
    val progress = remember(b) { Animatable(0f) }
    LaunchedEffect(b) {
        progress.snapTo(0f)
        progress.animateTo(1f, NexusMotion.easeOut(900))
    }
    val colors = listOf(NexusColors.Accent, NexusColors.Cyan, NexusColors.Green, NexusColors.Amber, NexusColors.Violet, NexusColors.MistDeep, NexusColors.Red)
    Column(richCard().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlyphIcon(Glyph.PROJECT, NexusColors.Mist, size = 14.dp)
            Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Badge(
                when (b.type) { "line" -> "꺾은선"; "pie" -> "비율"; else -> "막대" },
                NexusColors.Accent,
            )
        }
        Spacer(Modifier.height(10.dp))
        when (b.type) {
            "line" -> LineChart(b.points, progress.value, colors)
            "pie" -> PieChart(b.points, progress.value, colors)
            else -> BarChart(b.points, progress.value, colors)
        }
    }
}

@Composable
private fun BarChart(points: List<ChartPoint>, progress: Float, colors: List<Color>) {
    val measurer = rememberTextMeasurer()
    val dim = NexusColors.Dim
    val text = NexusColors.Text
    val hairline = NexusColors.Hairline
    val labelSize = if (points.size > 6) 9.sp else 10.5.sp
    Canvas(Modifier.fillMaxWidth().height(210.dp)) {
        val maxV = points.maxOf { it.value }.coerceAtLeast(0.0001f)
        val padTop = 24.dp.toPx()
        val padBottom = 28.dp.toPx()
        val padH = 6.dp.toPx()
        val chartH = (size.height - padTop - padBottom).coerceAtLeast(1f)
        val slot = (size.width - padH * 2) / points.size
        val barW = (slot * 0.56f).coerceAtMost(46.dp.toPx()).coerceAtLeast(4.dp.toPx())
        val baseY = padTop + chartH
        for (g in 1..2) {
            val y = padTop + chartH * g / 3f
            drawLine(hairline.copy(alpha = 0.55f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        drawLine(hairline, Offset(0f, baseY), Offset(size.width, baseY), 1.2.dp.toPx())
        val valueStyle = TextStyle(color = text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        val labelStyle = TextStyle(color = dim, fontSize = labelSize)
        points.forEachIndexed { i, p ->
            val frac = (p.value.coerceAtLeast(0f) / maxV) * progress
            val h = chartH * frac
            val cx = padH + slot * i + slot / 2f
            val top = baseY - h
            val color = colors[i % colors.size]
            drawRoundRect(
                color = color,
                topLeft = Offset(cx - barW / 2f, top),
                size = Size(barW, h.coerceAtLeast(0f)),
                cornerRadius = CornerRadius(minOf(barW / 2f, 9.dp.toPx())),
            )
            val vt = measurer.measure(p.display, valueStyle)
            drawText(vt, topLeft = Offset(cx - vt.size.width / 2f, (top - vt.size.height - 4.dp.toPx()).coerceAtLeast(0f)))
            val label = if (p.label.length > 7) p.label.take(6) + "…" else p.label
            val lt = measurer.measure(label, labelStyle)
            drawText(lt, topLeft = Offset((cx - lt.size.width / 2f).coerceIn(0f, (size.width - lt.size.width).coerceAtLeast(0f)), baseY + 7.dp.toPx()))
        }
    }
}

@Composable
private fun LineChart(points: List<ChartPoint>, progress: Float, colors: List<Color>) {
    val measurer = rememberTextMeasurer()
    val accent = colors.first()
    val panel = NexusColors.Panel
    val dim = NexusColors.Dim
    val text = NexusColors.Text
    val hairline = NexusColors.Hairline
    Canvas(Modifier.fillMaxWidth().height(210.dp)) {
        val maxV = points.maxOf { it.value }
        val minV = minOf(0f, points.minOf { it.value })
        val span = (maxV - minV).coerceAtLeast(0.0001f)
        val padTop = 26.dp.toPx()
        val padBottom = 28.dp.toPx()
        val padH = 16.dp.toPx()
        val chartH = (size.height - padTop - padBottom).coerceAtLeast(1f)
        val baseY = padTop + chartH
        for (g in 0..2) {
            val y = padTop + chartH * g / 2f
            drawLine(hairline.copy(alpha = 0.55f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        fun pt(i: Int): Offset {
            val x = if (points.size == 1) size.width / 2f else padH + (size.width - padH * 2) * i / (points.size - 1)
            val y = padTop + chartH * (1f - (points[i].value - minV) / span)
            return Offset(x, y)
        }
        val path = Path()
        points.forEachIndexed { i, _ ->
            val o = pt(i)
            if (i == 0) path.moveTo(o.x, o.y) else {
                val prev = pt(i - 1)
                val midX = (prev.x + o.x) / 2f
                path.cubicTo(midX, prev.y, midX, o.y, o.x, o.y)
            }
        }
        val area = Path().apply {
            addPath(path)
            val last = pt(points.lastIndex)
            val first = pt(0)
            lineTo(last.x, baseY)
            lineTo(first.x, baseY)
            close()
        }
        clipRect(left = 0f, top = 0f, right = size.width * progress, bottom = size.height) {
            drawPath(area, Brush.verticalGradient(listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0.02f)), startY = padTop, endY = baseY))
            drawPath(path, accent, style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            points.forEachIndexed { i, _ ->
                val o = pt(i)
                drawCircle(panel, radius = 5.dp.toPx(), center = o)
                drawCircle(accent, radius = 3.2.dp.toPx(), center = o)
            }
        }
        val valueStyle = TextStyle(color = text, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
        val labelStyle = TextStyle(color = dim, fontSize = if (points.size > 6) 9.sp else 10.5.sp)
        if (points.size <= 8) {
            points.forEachIndexed { i, p ->
                val o = pt(i)
                val vt = measurer.measure(p.display, valueStyle)
                drawText(vt, topLeft = Offset((o.x - vt.size.width / 2f).coerceIn(0f, (size.width - vt.size.width).coerceAtLeast(0f)), (o.y - vt.size.height - 8.dp.toPx()).coerceAtLeast(0f)))
            }
        }
        points.forEachIndexed { i, p ->
            val o = pt(i)
            val label = if (p.label.length > 6) p.label.take(5) + "…" else p.label
            val lt = measurer.measure(label, labelStyle)
            drawText(lt, topLeft = Offset((o.x - lt.size.width / 2f).coerceIn(0f, (size.width - lt.size.width).coerceAtLeast(0f)), baseY + 7.dp.toPx()))
        }
    }
}

@Composable
private fun PieChart(points: List<ChartPoint>, progress: Float, colors: List<Color>) {
    val total = points.sumOf { it.value.toDouble().coerceAtLeast(0.0) }.coerceAtLeast(0.0001)
    val top = points.maxByOrNull { it.value }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(206.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(186.dp)) {
                val stroke = 34.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                var start = -90f
                points.forEachIndexed { i, p ->
                    val full = ((p.value.coerceAtLeast(0f) / total) * 360.0).toFloat()
                    val sweep = full * progress
                    if (sweep > 0f) {
                        drawArc(
                            color = colors[i % colors.size],
                            startAngle = start,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Butt),
                        )
                    }
                    start += sweep
                }
            }
            if (top != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "${((top.value / total) * 100.0).roundToInt()}%",
                        color = NexusColors.Text.copy(alpha = (0.35f + 0.65f * progress).coerceIn(0f, 1f)),
                        fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp,
                    )
                    Text(top.label.take(10), color = NexusColors.Dim.copy(alpha = progress.coerceIn(0f, 1f)), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            points.forEachIndexed { i, p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(colors[i % colors.size]))
                    Spacer(Modifier.width(8.dp))
                    Text(p.label, color = NexusColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${p.display} · ${((p.value.coerceAtLeast(0f) / total) * 100.0).roundToInt()}%",
                        color = NexusColors.Dim, fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

// ── {callout:제목}내용{/callout} : 강조 박스 ──

@Composable
private fun CalloutView(b: RichBlock.Callout, baseSize: TextUnit, baseLine: TextUnit) {
    val tone = when {
        listOf("주의", "경고", "위험", "실수").any { b.title.contains(it) } -> NexusColors.Red
        listOf("팁", "꿀팁", "추천", "활용").any { b.title.contains(it) } -> NexusColors.Green
        listOf("핵심", "요약", "결론").any { b.title.contains(it) } -> NexusColors.Accent
        else -> NexusColors.Mist
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp)
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .background(tone.copy(alpha = 0.09f))
            .border(0.6.dp, tone.copy(alpha = 0.38f), RoundedCornerShape(12.dp)),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(tone.copy(alpha = 0.85f)))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.SPARKLE, tone, size = 12.dp)
                Spacer(Modifier.width(6.dp))
                Text(b.title, color = tone, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
            if (b.body.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                MarkdownPlain(b.body, color = NexusColors.Text.copy(alpha = 0.94f), fontSize = (baseSize.value - 0.5f).sp, lineHeight = (baseLine.value - 1f).sp)
            }
        }
    }
}

// ── {steps}항목1 | 항목2{/steps} : 인터랙티브 체크리스트 ──

@Composable
private fun StepsView(b: RichBlock.Steps) {
    val checked = remember(b) { mutableStateListOf<Boolean>().apply { repeat(b.items.size) { add(false) } } }
    val done = checked.count { it }
    val total = b.items.size.coerceAtLeast(1)
    val bar by animateFloatAsState(done.toFloat() / total, NexusMotion.springSnappy(), label = "stepsBar")
    Column(richCard().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            GlyphIcon(Glyph.LIST, NexusColors.Mist, size = 14.dp)
            Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(
                "$done/${b.items.size}",
                color = if (done == b.items.size && b.items.isNotEmpty()) NexusColors.Green else NexusColors.Dim,
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(NexusColors.Panel3)) {
            Box(Modifier.fillMaxWidth(bar.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(if (done == total) NexusColors.Green else NexusColors.Mist))
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            b.items.forEachIndexed { i, item ->
                val on = checked.getOrElse(i) { false }
                val bg by animateColorAsState(if (on) NexusColors.Green.copy(alpha = 0.12f) else NexusColors.Panel2, NexusMotion.easeOut(200), label = "stepBg")
                val pop by animateFloatAsState(if (on) 1.12f else 1f, NexusMotion.springBouncy(), label = "stepPop")
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg)
                        .clickable { if (i < checked.size) checked[i] = !on }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        Modifier.size(20.dp).scale(pop).clip(CircleShape)
                            .background(if (on) NexusColors.Green else NexusColors.Panel3)
                            .border(0.6.dp, if (on) NexusColors.Green else NexusColors.Hairline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) GlyphIcon(Glyph.CHECK, NexusColors.OnMist, size = 11.dp)
                        else Text("${i + 1}", color = NexusColors.Dim, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        item,
                        color = if (on) NexusColors.Dim else NexusColors.Text,
                        fontSize = 13.5.sp, lineHeight = 19.5.sp,
                        textDecoration = if (on) TextDecoration.LineThrough else null,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

// ── {spoiler:버튼라벨}숨긴 내용{/spoiler} : 접이식 힌트/정답 ──

@Composable
private fun SpoilerView(b: RichBlock.Spoiler, baseSize: TextUnit, baseLine: TextUnit) {
    var open by remember(b) { mutableStateOf(false) }
    // 1.0.42 — 화살표 방향: 접힘 = 아래(), 펼침 = 위(, 180° 회전)
    val rot by animateFloatAsState(if (open) 180f else 0f, NexusMotion.springSnappy(), label = "spoilerChevron")
    Column(richCard().animateContentSize(NexusMotion.springSnappy())) {
        Row(
            Modifier.fillMaxWidth().bouncyClick { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.DOWN, NexusColors.Mist, size = 13.dp, modifier = Modifier.rotate(rot))
            Spacer(Modifier.width(8.dp))
            Text(b.label, color = NexusColors.Mist, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (open) "접기" else "펼치기", color = NexusColors.Dim, fontSize = 11.sp)
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(NexusMotion.springLowBouncy()) + fadeIn(NexusMotion.easeOut(220)),
            exit = shrinkVertically(NexusMotion.springSnappy()) + fadeOut(tween(140)),
        ) {
            Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                MarkdownPlain(b.body, color = NexusColors.Text.copy(alpha = 0.94f), fontSize = (baseSize.value - 0.5f).sp, lineHeight = (baseLine.value - 1f).sp)
            }
        }
    }
}

// ── {widget:제목}HTML/JS{/widget} · {sim:제목}HTML/JS{/sim} : 인라인 인터랙티브 위젯 ──

/**
 * 1.0.47 — 채팅 말풍선 안 인라인 그래프·차트·SVG 승격 판정 (순수 로직 · 단위 테스트 대상).
 * AI 가 {widget} 대신 ```svg 또는 짧은(<120줄) ```html 그래프·차트·시뮬레이션 코드 블록을 뱉어도
 * 아티팩트 카드로 빼지 않고 말풍선 안 InlineWidgetCard(WebView) 로 바로 렌더링한다.
 */
object InlineChartPolicy {
    const val MAX_LINES = 120
    private val chartHints = listOf(
        "chart", "graph", "plot", "svg", "canvas", "시각화", "그래프", "차트", "도표", "포물선", "파동", "함수", "시뮬레이션",
        "axis", "좌표", "x축", "y축", "sin", "cos", "sine", "wave", "parabola", "slider", "input type=\"range\"",
    )

    /** 이 코드 블록을 아티팩트 카드 대신 말풍선 안 인라인으로 바로 그릴지 */
    fun isInlineChart(lang: String, code: String): Boolean {
        val c = code.trim()
        if (c.isEmpty()) return false
        val lines = code.count { it == '\n' } + 1
        if (lines > MAX_LINES) return false
        val l = lang.trim().lowercase()
        val lower = c.lowercase()
        // 1) SVG 코드 블록은 항상 말풍선 안에 바로 그린다
        if (l == "svg" || lower.startsWith("<svg")) return true
        // 2) 짧은 HTML 코드 블록 중 캔버스·SVG·스크립트 그래프/시트레이션인 것만 인라인 승격 (Three.js·큰 앱은 아티팩트로)
        val htmlLike = l == "html" || l == "htm" || lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.startsWith("<div") || lower.startsWith("<canvas")
        if (!htmlLike) return false
        if (lower.contains("three.module") || lower.contains("import * as three") || lower.contains("webgl")) return false
        val visual = lower.contains("<canvas") || lower.contains("<svg") || lower.contains("<script")
        val charty = chartHints.any { lower.contains(it) }
        return visual && charty
    }

    /** 인라인 카드 제목: <title> · <h1> · <h2> 순으로 꺼내고 없으면 "그래프" */
    fun titleFor(code: String): String {
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(code)?.groupValues?.get(1)?.trim().orEmpty()
        val h1 = Regex("(?is)<h[12][^>]*>(.*?)</h[12]>").find(code)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim().orEmpty()
        return (title.ifBlank { h1 }).ifBlank { "그래프" }.take(40)
    }
}

/** 위젯 HTML 을 현재 테마 색 CSS 변수와 기본 컨트롤 스타일로 감싼다 (순수 Kotlin, 단위 테스트 대상) */
fun widgetHtml(source: String, dark: Boolean): String {
    val bg = if (dark) "#15161A" else "#FFFFFF"
    val fg = if (dark) "#F5F5F7" else "#18181B"
    val sub = if (dark) "#A0A0A8" else "#5F5F66"
    val accent = if (dark) "#8C9EFF" else "#2563EB"
    val panel = if (dark) "#242429" else "#F2F0EB"
    val line = if (dark) "#2A2A2F" else "#E4E2DC"
    val cssVars = ":root{--nox-bg:$bg;--nox-fg:$fg;--nox-sub:$sub;--nox-accent:$accent;--nox-panel:$panel;--nox-line:$line;--nox-dark:${if (dark) 1 else 0};color-scheme:${if (dark) "dark" else "light"}}"
    val baseCss = "html,body{margin:0;padding:10px;background:var(--nox-bg);color:var(--nox-fg);" +
        "font-family:system-ui,-apple-system,'Noto Sans KR',sans-serif;font-size:13px;box-sizing:border-box;-webkit-tap-highlight-color:transparent;-webkit-user-select:none;user-select:none}" +
        "*{box-sizing:border-box}" +
        "input[type=range]{accent-color:var(--nox-accent);width:100%;height:30px}" +
        "button{background:var(--nox-panel);color:var(--nox-fg);border:1px solid var(--nox-line);border-radius:9px;padding:7px 11px;font-size:12.5px;font-weight:600}" +
        "button:active{transform:scale(.97)}" +
        "canvas,svg{max-width:100%}" +
        "a{color:var(--nox-accent)}"
    val head = "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>$cssVars$baseCss</style>"
    val trimmed = source.trim()
    val lower = trimmed.lowercase()
    return if (lower.startsWith("<!doctype") || lower.startsWith("<html")) {
        val idx = trimmed.indexOf("</head>", ignoreCase = true)
        if (idx >= 0) trimmed.substring(0, idx) + head + trimmed.substring(idx)
        else head + trimmed
    } else {
        "<!doctype html><html lang=\"ko\"><head>$head</head><body>$trimmed</body></html>"
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InlineWidgetBlock(b: RichBlock.Widget) {
    InlineWidgetCard(title = b.title, source = b.source)
}

/** 1.0.47 — 말풍선 안 인라인 위젯·그래프 카드 (공개: RichBlock.Widget · 인라인 SVG/HTML 그래프 승격 겸용) */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InlineWidgetCard(title: String, source: String, sessionId: Long? = null) {
    val dark = NexusColors.isDark
    val context = LocalContext.current
    var refreshKey by remember(title, source) { mutableIntStateOf(0) }
    val html = remember(source, dark, refreshKey) { widgetHtml(source, dark) }
    val bgColor = if (dark) 0xFF15161A.toInt() else 0xFFFFFFFF.toInt()
    Column(richCard()) {
        Row(
            Modifier.fillMaxWidth().background(NexusColors.Panel2).padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.BOLT, NexusColors.Mist, size = 14.dp)
            Spacer(Modifier.width(7.dp))
            Text(
                title, color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            ClaudeButton("새로고침", { refreshKey += 1 }, compact = true, glyph = Glyph.REFRESH)
            Spacer(Modifier.width(4.dp))
            ClaudeButton("크게 보기", {
                // 1.0.97 — 이 위젯이 있던 대화방 id 를 뷰어에 넘긴다. 자동화 화면이면 팀 방 id (없으면 0 → 홈 방으로 새지 않게 막음)
                val app = context.applicationContext as? com.nexus.agent.NexusApp
                val sid = sessionId ?: if (com.nexus.agent.NexusApp.activeScreenName == "AUTOMATION") {
                    app?.team?.state?.value?.session?.chatId?.takeIf { it > 0L } ?: 0L
                } else app?.agent?.activeSessionId?.value
                ArtifactSheet.open(title.replace(Regex("[\\\\/:*?\"<>|\\n]"), "_").take(40) + ".html", html, sessionId = sid)
            }, compact = true, glyph = Glyph.ARTIFACT)
        }
        Box(Modifier.fillMaxWidth().height(WIDGET_HEIGHT_DP.dp).background(Color(bgColor))) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(bgColor)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.builtInZoomControls = false
                        webViewClient = WebViewClient()
                        // 슬라이더·조이스틱·Canvas 드래그가 채팅 LazyColumn 스크롤에 뺏기지 않게
                        setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
                    }
                },
                update = { view ->
                    val key = "$refreshKey|$dark|$source"
                    view.setBackgroundColor(bgColor)
                    if (view.tag != key) {
                        view.tag = key
                        view.loadDataWithBaseURL("https://nexus.local/", html, "text/html", "UTF-8", null)
                    }
                },
            )
        }
    }
}

const val WIDGET_HEIGHT_DP = 360

// ─────────────────────────── 1.0.76 신규 위젯 렌더러 ───────────────────────────

@Composable
private fun TimelineView(b: RichBlock.Timeline) {
    Column(richCard().padding(14.dp)) {
        Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
        Spacer(Modifier.height(8.dp))
        b.items.forEachIndexed { i, item ->
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.width(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(NexusColors.Mist))
                    if (i < b.items.lastIndex) Box(Modifier.width(2.dp).height(38.dp).background(NexusColors.Hairline))
                }
                Column(Modifier.weight(1f).padding(start = 8.dp, bottom = 8.dp)) {
                    Text(item.time, color = NexusColors.Mist, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(item.title, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    if (item.desc.isNotBlank()) Text(item.desc, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 1.dp))
                }
            }
        }
    }
}

@Composable
private fun RemoteImage(url: String, modifier: Modifier = Modifier) {
    var bmp by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val conn = java.net.URL(url).openConnection()
                if (conn is java.net.HttpURLConnection) {
                    conn.connectTimeout = 8_000; conn.readTimeout = 8_000
                    conn.setRequestProperty("User-Agent", "NOX-Android/1.0")
                }
                conn.getInputStream().use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
        if (loaded != null) bmp = loaded else failed = true
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val img = bmp
        when {
            img != null -> Image(bitmap = img.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            failed -> Text("이미지를 불러올 수 없어요", color = NexusColors.Dim, fontSize = 11.5.sp)
            else -> SmallSpinner()
        }
    }
}

@Composable
private fun WebImagesView(b: RichBlock.WebImages) {
    Column(richCard().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(Glyph.PHOTO, NexusColors.Mist, size = 14.dp)
            Spacer(Modifier.width(6.dp))
            Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        b.items.forEach { item ->
            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                RemoteImage(item.url, Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2))
                if (item.caption.isNotBlank()) {
                    Text(item.caption, color = NexusColors.Text, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 5.dp))
                }
                Text(if (item.source.isNotBlank()) "출처: " + item.source else item.url, color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun DiagramView(b: RichBlock.Diagram) {
    val html = remember(b.kind, b.source) {
        if (b.kind == "svg") {
            "<div style=\"display:flex;justify-content:center;align-items:center;height:100%;padding:8px;box-sizing:border-box\">" + b.source + "</div>"
        } else {
            val esc = b.source.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            "<!doctype html><html><head><meta charset=\"utf-8\"></head><body>" +
                "<pre class=\"mermaid\" style=\"background:transparent;color:var(--nox-fg);text-align:center\">" + esc + "</pre>" +
                "<script type=\"module\">import mermaid from 'https://cdn.jsdelivr.net/npm/mermaid@10/dist/mermaid.esm.min.mjs';mermaid.initialize({startOnLoad:true,theme:'dark',securityLevel:'strict'});</script>" +
                "</body></html>"
        }
    }
    InlineWidgetCard(b.title, html)
}

@Composable
private fun RadarView(b: RichBlock.Radar) {
    val colors = listOf(NexusColors.Mist, NexusColors.Violet, NexusColors.Amber, NexusColors.Green)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = NexusColors.Dim, fontSize = 10.sp)
    Column(richCard().padding(14.dp)) {
        Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Canvas(Modifier.fillMaxWidth().height(220.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f + 4f
            val r = minOf(size.width, size.height) * 0.34f
            val n = b.axes.size.coerceAtLeast(3)
            fun pt(i: Int, frac: Float): Offset {
                val a = -Math.PI / 2 + i * 2 * Math.PI / n
                return Offset(cx + kotlin.math.cos(a).toFloat() * r * frac, cy + kotlin.math.sin(a).toFloat() * r * frac)
            }
            for (ring in 1..4) {
                val p = Path()
                for (i in 0 until n) { val q = pt(i, ring / 4f); if (i == 0) p.moveTo(q.x, q.y) else p.lineTo(q.x, q.y) }
                p.close()
                drawPath(p, NexusColors.Hairline, style = Stroke(1.dp.toPx()))
            }
            for (i in 0 until n) drawLine(NexusColors.Hairline, Offset(cx, cy), pt(i, 1f), 1.dp.toPx())
            val maxV = b.series.flatMap { it.points }.maxOfOrNull { it.value }?.coerceAtLeast(1f) ?: 1f
            b.series.forEachIndexed { si, sr ->
                val col = colors[si % colors.size]
                val path = Path()
                for (i in 0 until n) {
                    val v = sr.points.firstOrNull { it.axis == b.axes[i] }?.value ?: 0f
                    val q = pt(i, (v / maxV).coerceIn(0f, 1f))
                    if (i == 0) path.moveTo(q.x, q.y) else path.lineTo(q.x, q.y)
                }
                path.close()
                drawPath(path, col.copy(alpha = 0.22f))
                drawPath(path, col, style = Stroke(2.dp.toPx()))
            }
            for (i in 0 until n) {
                val q = pt(i, 1.18f)
                val tl = measurer.measure(b.axes.getOrElse(i) { "" }, labelStyle)
                drawText(tl, topLeft = Offset(q.x - tl.size.width / 2f, q.y - tl.size.height / 2f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            b.series.forEachIndexed { i, sr ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(colors[i % colors.size]))
                    Spacer(Modifier.width(4.dp))
                    Text(sr.name, color = NexusColors.Dim, fontSize = 11.sp)
                }
            }
        }
    }
}

private fun formatGanttDay(day: Long): String =
    if (day > 100_000L) runCatching { java.time.LocalDate.ofEpochDay(day).toString().substring(5) }.getOrDefault("D$day") else "D$day"

@Composable
private fun GanttView(b: RichBlock.Gantt) {
    val total = (b.maxDay - b.minDay + 1).coerceAtLeast(1L).toFloat()
    Column(richCard().padding(14.dp)) {
        Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        b.tasks.forEach { t ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.name, color = NexusColors.Text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(92.dp))
                BoxWithConstraints(Modifier.weight(1f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(NexusColors.Panel2)) {
                    val startF = ((t.startDay - b.minDay) / total).coerceIn(0f, 1f)
                    val lenF = ((t.endDay - t.startDay + 1) / total).coerceIn(0.06f, 1f - startF)
                    Box(Modifier.offset(x = maxWidth * startF).width(maxWidth * lenF).fillMaxHeight().clip(RoundedCornerShape(7.dp)).background(NexusColors.Mist))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().padding(start = 92.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatGanttDay(b.minDay), color = NexusColors.Faint, fontSize = 10.sp)
            Text(formatGanttDay(b.maxDay), color = NexusColors.Faint, fontSize = 10.sp)
        }
    }
}

@Composable
private fun FormulaGraphView(b: RichBlock.FormulaGraph) {
    val pts = remember(b.expr) {
        (0..200).map { i ->
            val x = -10.0 + 20.0 * i / 200.0
            x to CodingModules.evalExpr(b.expr, x)
        }
    }
    val finite = pts.mapNotNull { it.second }.filter { it.isFinite() && kotlin.math.abs(it) < 1e6 }
    val yMin = (finite.minOrNull() ?: -1.0).let { if (it > 0) -1.0 else it * 1.1 - 0.5 }
    val yMax = (finite.maxOrNull() ?: 1.0).let { if (it < 0) 1.0 else it * 1.1 + 0.5 }
    Column(richCard().padding(14.dp)) {
        Text("y = " + b.expr, color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (b.note.isNotBlank()) Text(b.note, color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.height(8.dp))
        Canvas(Modifier.fillMaxWidth().height(190.dp)) {
            val w = size.width; val h = size.height
            fun sx(x: Double) = ((x + 10.0) / 20.0 * w).toFloat()
            fun sy(y: Double) = (h - (y - yMin) / (yMax - yMin) * h).toFloat()
            // 눈금
            for (gx in -10..10 step 2) drawLine(NexusColors.Hairline, Offset(sx(gx.toDouble()), 0f), Offset(sx(gx.toDouble()), h), 1f)
            val y0 = sy(0.0)
            if (y0 in 0f..h) drawLine(NexusColors.Faint, Offset(0f, y0), Offset(w, y0), 1.5f)
            val x0 = sx(0.0)
            if (x0 in 0f..w) drawLine(NexusColors.Faint, Offset(x0, 0f), Offset(x0, h), 1.5f)
            // 곡선
            val path = Path()
            var started = false
            pts.forEach { (x, y) ->
                if (y == null || !y.isFinite()) { started = false; return@forEach }
                val py = sy(y).coerceIn(-h * 4f, h * 5f)
                if (!started) { path.moveTo(sx(x), py); started = true } else path.lineTo(sx(x), py)
            }
            drawPath(path, NexusColors.Mist, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun BeforeAfterView(b: RichBlock.BeforeAfter) {
    Column(richCard().padding(14.dp)) {
        Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        listOf("Before" to b.before, "After" to b.after).forEachIndexed { i, (label, body) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (i == 0) NexusColors.Red else NexusColors.Green))
                Spacer(Modifier.width(6.dp))
                Text(label, color = if (i == 0) NexusColors.Red else NexusColors.Green, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(body, color = NexusColors.Text, fontSize = 12.5.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp).clip(RoundedCornerShape(8.dp)).background(NexusColors.Panel2).padding(10.dp))
        }
    }
}

@Composable
private fun InfographicView(b: RichBlock.Infographic) {
    Column(richCard().padding(14.dp)) {
        Text(b.title, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            b.stats.take(4).forEach { st ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2).padding(vertical = 10.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(st.value, color = NexusColors.Mist, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(st.label, color = NexusColors.Text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (st.desc.isNotBlank()) Text(st.desc, color = NexusColors.Faint, fontSize = 10.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
        if (b.summary.isNotBlank()) {
            Text(b.summary, color = NexusColors.Text.copy(alpha = 0.86f), fontSize = 12.5.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 9.dp))
        }
    }
}
