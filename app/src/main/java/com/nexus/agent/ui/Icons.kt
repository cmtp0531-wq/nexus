package com.nexus.agent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 1.0.115 — SF Symbols · Lucide 급 균일한 얇은 선 아이콘 기본 두께 (모든 Glyph 공통 · 광학 밸런스) */
const val GLYPH_DEFAULT_WEIGHT = 1.6f

/** 외부 아이콘 라이브러리 없이 선으로 그리는 둥근 아이콘들 */
enum class Glyph { MIC, MIC_OFF, SEND, STOP, BACK, CHEVRON, GEAR, SPARKLE, TOUCH, WAVE, BOOK, CLOCK, LIST, CLOSE, CHECK, BOLT, PLUS, DOWN, CLOUD, MENU, TRASH, CODE, ARTIFACT, CAMERA, CAMERA_OFF, REMOTE, PHONE, COPY, REFRESH, ATTACH, SEARCH,
    // 1.0.23 — 12대 메뉴·미디어·플러그인용 통일 모노크롬 라인 아이콘
    PROJECT, LIBRARY, PHOTO, VIDEO, PLAY, SCHEDULE, PLUGIN, AGENT, KEY, SCISSORS, SHARE, DOWNLOAD, GLOBE, MAIL, LINK, CONTACT, CLIPBOARD, GITHUB, DOC, PENCIL, PIN, SUN,
    // 1.0.24 — 깊게 생각하기(다중 AI 병렬 종합)
    DEEP,
    // 1.0.32 — 심층리서치(돋보기 + 문서 줄)
    RESEARCH,
    // 1.0.34 — 자동화 멀티 에이전트 협업실(세 에이전트 팀)
    TEAM,
    // 1.0.37 — 알림 감시
    BELL,
    // 1.0.43 — 인용 답장 · 이모지 리액션
    REPLY, REACTION,
    // 1.0.53 — 음성 읽기 ON/OFF 토글 (스피커 / 스피커 끄기)
    SOUND, SOUND_OFF }

@Composable
fun GlyphIcon(glyph: Glyph, color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp, weight: Float = GLYPH_DEFAULT_WEIGHT) {
    // 1.0.115 — 모든 아이콘을 균일한 얇은 선(1.6dp 기본) · 둥근 끝/이음으로 일관되게 그린다
    Canvas(modifier.size(size)) { drawGlyph(glyph, color, weight.dp.toPx()) }
}

fun DrawScope.drawGlyph(glyph: Glyph, color: Color, sw: Float) {
    val w = size.width
    val h = size.height
    // 1.0.115 — Lucide · SF Symbols 처럼 둥근 캡·둥근 이음으로 통일 (광학 보정: 0.08~0.92 안전 여백)
    val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        drawLine(color, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), sw, StrokeCap.Round)

    when (glyph) {
        Glyph.MIC -> {
            drawRoundRect(color, Offset(w * 0.36f, h * 0.10f), Size(w * 0.28f, h * 0.50f), CornerRadius(w * 0.14f), style = st)
            drawArc(color, 0f, 180f, false, Offset(w * 0.24f, h * 0.26f), Size(w * 0.52f, h * 0.46f), style = st)
            line(0.5f, 0.72f, 0.5f, 0.88f)
        }
        Glyph.SEND -> {
            line(0.5f, 0.82f, 0.5f, 0.2f)
            line(0.24f, 0.44f, 0.5f, 0.18f)
            line(0.76f, 0.44f, 0.5f, 0.18f)
        }
        Glyph.STOP -> drawRoundRect(color, Offset(w * 0.3f, h * 0.3f), Size(w * 0.4f, h * 0.4f), CornerRadius(w * 0.08f))
        Glyph.BELL -> {
            val p = Path()
            p.moveTo(w * 0.22f, h * 0.68f)
            p.lineTo(w * 0.22f, h * 0.46f)
            p.quadraticTo(w * 0.22f, h * 0.2f, w * 0.5f, h * 0.2f)
            p.quadraticTo(w * 0.78f, h * 0.2f, w * 0.78f, h * 0.46f)
            p.lineTo(w * 0.78f, h * 0.68f)
            p.close()
            drawPath(p, color, style = st)
            line(0.5f, 0.12f, 0.5f, 0.2f)
            drawArc(color, 0f, 180f, false, Offset(w * 0.38f, h * 0.66f), Size(w * 0.24f, h * 0.2f), style = st)
        }
        Glyph.BACK -> { line(0.62f, 0.18f, 0.32f, 0.5f); line(0.32f, 0.5f, 0.62f, 0.82f) }
        Glyph.CHEVRON -> { line(0.4f, 0.22f, 0.64f, 0.5f); line(0.64f, 0.5f, 0.4f, 0.78f) }
        Glyph.PLUS -> { line(0.5f, 0.2f, 0.5f, 0.8f); line(0.2f, 0.5f, 0.8f, 0.5f) }
        Glyph.DOWN -> { line(0.24f, 0.4f, 0.5f, 0.64f); line(0.5f, 0.64f, 0.76f, 0.4f) }
        Glyph.CLOSE -> { line(0.26f, 0.26f, 0.74f, 0.74f); line(0.74f, 0.26f, 0.26f, 0.74f) }
        Glyph.CHECK -> { line(0.22f, 0.52f, 0.42f, 0.72f); line(0.42f, 0.72f, 0.80f, 0.30f) }
        Glyph.GEAR -> {
            val c = Offset(w / 2, h / 2)
            for (i in 0 until 8) {
                rotate(i * 45f, c) {
                    drawRoundRect(color, Offset(w * 0.43f, h * 0.06f), Size(w * 0.14f, h * 0.2f), CornerRadius(w * 0.05f))
                }
            }
            drawCircle(color, w * 0.30f, c, style = Stroke(sw * 1.4f))
            drawCircle(color, w * 0.10f, c, style = st)
        }
        Glyph.SPARKLE -> {
            // 1.0.115 — 채우기 대신 균일한 얇은 선 4각 스파클 (SF Symbols sparkle 톤)
            val p = Path()
            val cx = w * 0.5f; val cy = h * 0.5f; val r = w * 0.38f; val k = w * 0.085f
            p.moveTo(cx, cy - r)
            p.quadraticTo(cx + k, cy - k, cx + r, cy)
            p.quadraticTo(cx + k, cy + k, cx, cy + r)
            p.quadraticTo(cx - k, cy + k, cx - r, cy)
            p.quadraticTo(cx - k, cy - k, cx, cy - r)
            p.close()
            drawPath(p, color, style = st)
        }
        Glyph.TOUCH -> {
            drawCircle(color, w * 0.12f, Offset(w / 2, h / 2))
            drawCircle(color, w * 0.26f, Offset(w / 2, h / 2), style = st)
            drawCircle(color.copy(alpha = color.alpha * 0.5f), w * 0.42f, Offset(w / 2, h / 2), style = st)
        }
        Glyph.WAVE -> {
            val xs = listOf(0.22f, 0.38f, 0.54f, 0.70f, 0.84f)
            val hs = listOf(0.22f, 0.5f, 0.7f, 0.42f, 0.2f)
            xs.forEachIndexed { i, x -> line(x, 0.5f - hs[i] / 2, x, 0.5f + hs[i] / 2) }
        }
        Glyph.BOOK -> {
            drawRoundRect(color, Offset(w * 0.2f, h * 0.14f), Size(w * 0.6f, h * 0.72f), CornerRadius(w * 0.1f), style = st)
            line(0.36f, 0.36f, 0.64f, 0.36f)
            line(0.36f, 0.52f, 0.58f, 0.52f)
        }
        Glyph.CLOCK -> {
            drawCircle(color, w * 0.38f, Offset(w / 2, h / 2), style = st)
            line(0.5f, 0.5f, 0.5f, 0.28f)
            line(0.5f, 0.5f, 0.66f, 0.58f)
        }
        Glyph.LIST -> {
            listOf(0.3f, 0.5f, 0.7f).forEach { y ->
                drawCircle(color, sw * 0.8f, Offset(w * 0.24f, h * y))
                line(0.38f, y, 0.8f, y)
            }
        }
        Glyph.MENU -> {
            line(0.2f, 0.3f, 0.8f, 0.3f)
            line(0.2f, 0.5f, 0.8f, 0.5f)
            line(0.2f, 0.7f, 0.8f, 0.7f)
        }
        Glyph.TRASH -> {
            line(0.22f, 0.3f, 0.78f, 0.3f)
            line(0.4f, 0.18f, 0.6f, 0.18f)
            drawRoundRect(color, Offset(w * 0.3f, h * 0.36f), Size(w * 0.4f, h * 0.46f), CornerRadius(w * 0.08f), style = st)
            line(0.44f, 0.48f, 0.44f, 0.70f)
            line(0.56f, 0.48f, 0.56f, 0.70f)
        }
        Glyph.BOLT -> {
            val p = Path()
            p.moveTo(w * 0.58f, h * 0.08f)
            p.lineTo(w * 0.24f, h * 0.56f)
            p.lineTo(w * 0.48f, h * 0.56f)
            p.lineTo(w * 0.40f, h * 0.92f)
            p.lineTo(w * 0.76f, h * 0.42f)
            p.lineTo(w * 0.52f, h * 0.42f)
            p.close()
            drawPath(p, color, style = st)
        }
        Glyph.CLOUD -> {
            // 1.0.115 — 채운 원 4개 대신 하나의 둥근 구름 윤곽선 (얇고 균일)
            val p = Path()
            p.moveTo(w * 0.30f, h * 0.76f)
            p.quadraticTo(w * 0.12f, h * 0.76f, w * 0.14f, h * 0.58f)
            p.quadraticTo(w * 0.15f, h * 0.44f, w * 0.30f, h * 0.44f)
            p.quadraticTo(w * 0.34f, h * 0.22f, w * 0.54f, h * 0.24f)
            p.quadraticTo(w * 0.72f, h * 0.25f, w * 0.74f, h * 0.44f)
            p.quadraticTo(w * 0.88f, h * 0.44f, w * 0.86f, h * 0.61f)
            p.quadraticTo(w * 0.85f, h * 0.76f, w * 0.70f, h * 0.76f)
            p.close()
            drawPath(p, color, style = st)
        }
        Glyph.CODE -> {
            line(0.40f, 0.28f, 0.17f, 0.50f); line(0.17f, 0.50f, 0.40f, 0.72f)
            line(0.60f, 0.28f, 0.83f, 0.50f); line(0.83f, 0.50f, 0.60f, 0.72f)
            line(0.56f, 0.16f, 0.44f, 0.84f)
        }
        Glyph.ARTIFACT -> {
            // 겹쳐진 카드 두 장
            drawRoundRect(color, Offset(w * 0.32f, h * 0.32f), Size(w * 0.52f, h * 0.52f), CornerRadius(w * 0.12f), style = st)
            line(0.18f, 0.18f, 0.66f, 0.18f); line(0.18f, 0.18f, 0.18f, 0.66f)
        }
        Glyph.CAMERA -> {
            drawRoundRect(color, Offset(w * 0.13f, h * 0.30f), Size(w * 0.74f, h * 0.50f), CornerRadius(w * 0.12f), style = st)
            drawCircle(color, w * 0.15f, Offset(w * 0.50f, h * 0.56f), style = st)
            line(0.33f, 0.30f, 0.40f, 0.20f); line(0.40f, 0.20f, 0.60f, 0.20f); line(0.60f, 0.20f, 0.67f, 0.30f)
        }
        Glyph.REMOTE -> {
            drawRoundRect(color, Offset(w * 0.12f, h * 0.17f), Size(w * 0.76f, h * 0.52f), CornerRadius(w * 0.10f), style = st)
            line(0.50f, 0.69f, 0.50f, 0.84f)
            line(0.33f, 0.84f, 0.67f, 0.84f)
        }
        // 1.0.22 — 통일된 모노크롬 라인 아이콘 (이모지 대신 전부 이 Canvas 로 그린다)
        Glyph.PHONE -> {
            val p = Path()
            p.moveTo(w * 0.26f, h * 0.12f)
            p.lineTo(w * 0.42f, h * 0.28f)
            p.lineTo(w * 0.33f, h * 0.39f)
            p.quadraticTo(w * 0.42f, h * 0.60f, w * 0.61f, h * 0.67f)
            p.lineTo(w * 0.72f, h * 0.58f)
            p.lineTo(w * 0.88f, h * 0.74f)
            p.lineTo(w * 0.76f, h * 0.88f)
            p.quadraticTo(w * 0.22f, h * 0.72f, w * 0.12f, h * 0.24f)
            p.close()
            drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Glyph.MIC_OFF -> {
            drawRoundRect(color, Offset(w * 0.36f, h * 0.10f), Size(w * 0.28f, h * 0.50f), CornerRadius(w * 0.14f), style = st)
            drawArc(color, 0f, 180f, false, Offset(w * 0.24f, h * 0.26f), Size(w * 0.52f, h * 0.46f), style = st)
            line(0.5f, 0.72f, 0.5f, 0.88f)
            line(0.18f, 0.14f, 0.82f, 0.86f)
        }
        Glyph.CAMERA_OFF -> {
            drawRoundRect(color, Offset(w * 0.13f, h * 0.30f), Size(w * 0.74f, h * 0.50f), CornerRadius(w * 0.12f), style = st)
            drawCircle(color, w * 0.15f, Offset(w * 0.50f, h * 0.56f), style = st)
            line(0.16f, 0.16f, 0.84f, 0.84f)
        }
        Glyph.COPY -> {
            drawRoundRect(color, Offset(w * 0.32f, h * 0.32f), Size(w * 0.50f, h * 0.54f), CornerRadius(w * 0.10f), style = st)
            drawRoundRect(color, Offset(w * 0.18f, h * 0.14f), Size(w * 0.46f, h * 0.18f), CornerRadius(w * 0.08f), style = st)
        }
        Glyph.REFRESH -> {
            drawArc(color, -60f, 300f, false, Offset(w * 0.20f, h * 0.20f), Size(w * 0.60f, h * 0.60f), style = Stroke(sw, cap = StrokeCap.Round))
            line(0.66f, 0.14f, 0.74f, 0.30f); line(0.74f, 0.30f, 0.57f, 0.33f)
        }
        Glyph.ATTACH -> {
            drawArc(color, 110f, 300f, false, Offset(w * 0.28f, h * 0.10f), Size(w * 0.42f, h * 0.76f), style = Stroke(sw, cap = StrokeCap.Round))
            line(0.36f, 0.40f, 0.36f, 0.72f)
            drawArc(color, 110f, 260f, false, Offset(w * 0.40f, h * 0.34f), Size(w * 0.28f, h * 0.42f), style = Stroke(sw * 0.85f, cap = StrokeCap.Round))
        }
        Glyph.SEARCH -> {
            drawCircle(color, w * 0.28f, Offset(w * 0.44f, h * 0.42f), style = st)
            line(0.64f, 0.64f, 0.84f, 0.84f)
        }
        // ── 1.0.23 ──
        Glyph.PROJECT -> {
            val p = Path()
            p.moveTo(w * 0.14f, h * 0.30f); p.lineTo(w * 0.42f, h * 0.30f); p.lineTo(w * 0.50f, h * 0.40f)
            p.lineTo(w * 0.86f, h * 0.40f); p.lineTo(w * 0.86f, h * 0.80f); p.lineTo(w * 0.14f, h * 0.80f); p.close()
            drawPath(p, color, style = st)
        }
        Glyph.LIBRARY -> {
            // 겹쳐진 카드 세 장 (보관함)
            drawRoundRect(color, Offset(w * 0.26f, h * 0.16f), Size(w * 0.58f, h * 0.52f), CornerRadius(w * 0.09f), style = st)
            line(0.18f, 0.28f, 0.18f, 0.72f); line(0.18f, 0.72f, 0.62f, 0.72f)
            line(0.26f, 0.82f, 0.74f, 0.82f); line(0.74f, 0.82f, 0.82f, 0.74f)
        }
        Glyph.PHOTO -> {
            drawRoundRect(color, Offset(w * 0.14f, h * 0.22f), Size(w * 0.72f, h * 0.58f), CornerRadius(w * 0.10f), style = st)
            drawCircle(color, w * 0.055f, Offset(w * 0.34f, h * 0.40f))
            val p = Path()
            p.moveTo(w * 0.20f, h * 0.74f); p.lineTo(w * 0.42f, h * 0.52f); p.lineTo(w * 0.56f, h * 0.64f)
            p.lineTo(w * 0.68f, h * 0.56f); p.lineTo(w * 0.82f, h * 0.72f)
            drawPath(p, color, style = st)
        }
        Glyph.VIDEO -> {
            drawRoundRect(color, Offset(w * 0.12f, h * 0.24f), Size(w * 0.76f, h * 0.52f), CornerRadius(w * 0.12f), style = st)
            val p = Path()
            p.moveTo(w * 0.42f, h * 0.38f); p.lineTo(w * 0.64f, h * 0.50f); p.lineTo(w * 0.42f, h * 0.62f); p.close()
            drawPath(p, color, style = st)
        }
        Glyph.PLAY -> {
            // 1.0.115 — 채운 삼각형 대신 둥근 얇은 선 삼각형 (Lucide play)
            val p = Path()
            p.moveTo(w * 0.32f, h * 0.20f); p.lineTo(w * 0.80f, h * 0.50f); p.lineTo(w * 0.32f, h * 0.80f); p.close()
            drawPath(p, color, style = st)
        }
        Glyph.SCHEDULE -> {
            drawRoundRect(color, Offset(w * 0.16f, h * 0.26f), Size(w * 0.68f, h * 0.58f), CornerRadius(w * 0.10f), style = st)
            line(0.16f, 0.44f, 0.84f, 0.44f)
            line(0.34f, 0.16f, 0.34f, 0.32f); line(0.66f, 0.16f, 0.66f, 0.32f)
            listOf(0.34f, 0.50f, 0.66f).forEach { x -> drawCircle(color, sw * 0.85f, Offset(w * x, h * 0.60f)) }
        }
        Glyph.PLUGIN -> {
            line(0.36f, 0.14f, 0.36f, 0.34f); line(0.64f, 0.14f, 0.64f, 0.34f)
            drawRoundRect(color, Offset(w * 0.28f, h * 0.34f), Size(w * 0.44f, h * 0.28f), CornerRadius(w * 0.10f), style = st)
            line(0.50f, 0.62f, 0.50f, 0.86f)
        }
        Glyph.AGENT -> {
            drawRoundRect(color, Offset(w * 0.14f, h * 0.28f), Size(w * 0.72f, h * 0.46f), CornerRadius(w * 0.14f), style = st)
            line(0.50f, 0.14f, 0.50f, 0.28f); drawCircle(color, w * 0.035f, Offset(w * 0.50f, h * 0.13f))
            drawCircle(color, w * 0.035f, Offset(w * 0.36f, h * 0.51f)); drawCircle(color, w * 0.035f, Offset(w * 0.64f, h * 0.51f))
            line(0.40f, 0.63f, 0.60f, 0.63f)
        }
        Glyph.KEY -> {
            drawCircle(color, w * 0.12f, Offset(w * 0.30f, h * 0.50f), style = st)
            line(0.42f, 0.50f, 0.86f, 0.50f)
            line(0.70f, 0.50f, 0.70f, 0.64f); line(0.82f, 0.50f, 0.82f, 0.62f)
        }
        Glyph.SCISSORS -> {
            line(0.30f, 0.18f, 0.60f, 0.62f); line(0.70f, 0.18f, 0.40f, 0.62f)
            drawCircle(color, w * 0.085f, Offset(w * 0.32f, h * 0.73f), style = st)
            drawCircle(color, w * 0.085f, Offset(w * 0.68f, h * 0.73f), style = st)
        }
        Glyph.SHARE -> {
            drawCircle(color, w * 0.06f, Offset(w * 0.72f, h * 0.24f), style = st)
            drawCircle(color, w * 0.06f, Offset(w * 0.28f, h * 0.50f), style = st)
            drawCircle(color, w * 0.06f, Offset(w * 0.72f, h * 0.76f), style = st)
            line(0.33f, 0.47f, 0.67f, 0.28f); line(0.33f, 0.53f, 0.67f, 0.72f)
        }
        Glyph.DOWNLOAD -> {
            line(0.50f, 0.16f, 0.50f, 0.62f); line(0.32f, 0.44f, 0.50f, 0.62f); line(0.68f, 0.44f, 0.50f, 0.62f)
            val p = Path(); p.moveTo(w * 0.18f, h * 0.66f); p.lineTo(w * 0.18f, h * 0.82f); p.lineTo(w * 0.82f, h * 0.82f); p.lineTo(w * 0.82f, h * 0.66f)
            drawPath(p, color, style = st)
        }
        Glyph.GLOBE -> {
            drawCircle(color, w * 0.37f, Offset(w * 0.50f, h * 0.50f), style = st)
            drawOval(color, Offset(w * 0.33f, h * 0.13f), Size(w * 0.34f, h * 0.74f), style = st)
            line(0.14f, 0.50f, 0.86f, 0.50f)
        }
        Glyph.MAIL -> {
            drawRoundRect(color, Offset(w * 0.12f, h * 0.26f), Size(w * 0.76f, h * 0.48f), CornerRadius(w * 0.08f), style = st)
            val p = Path(); p.moveTo(w * 0.16f, h * 0.32f); p.lineTo(w * 0.50f, h * 0.54f); p.lineTo(w * 0.84f, h * 0.32f)
            drawPath(p, color, style = st)
        }
        Glyph.LINK -> {
            drawRoundRect(color, Offset(w * 0.14f, h * 0.41f), Size(w * 0.36f, h * 0.20f), CornerRadius(w * 0.10f), style = st)
            drawRoundRect(color, Offset(w * 0.50f, h * 0.41f), Size(w * 0.36f, h * 0.20f), CornerRadius(w * 0.10f), style = st)
            line(0.42f, 0.51f, 0.58f, 0.51f)
        }
        Glyph.CONTACT -> {
            drawCircle(color, w * 0.14f, Offset(w * 0.50f, h * 0.32f), style = st)
            drawArc(color, 200f, 140f, false, Offset(w * 0.18f, h * 0.48f), Size(w * 0.64f, h * 0.56f), style = Stroke(sw, cap = StrokeCap.Round))
        }
        Glyph.CLIPBOARD -> {
            drawRoundRect(color, Offset(w * 0.22f, h * 0.20f), Size(w * 0.56f, h * 0.64f), CornerRadius(w * 0.08f), style = st)
            drawRoundRect(color, Offset(w * 0.38f, h * 0.12f), Size(w * 0.24f, h * 0.13f), CornerRadius(w * 0.05f), style = st)
            line(0.34f, 0.48f, 0.66f, 0.48f); line(0.34f, 0.62f, 0.58f, 0.62f)
        }
        Glyph.GITHUB -> {
            drawCircle(color, w * 0.07f, Offset(w * 0.32f, h * 0.24f), style = st)
            drawCircle(color, w * 0.07f, Offset(w * 0.32f, h * 0.74f), style = st)
            drawCircle(color, w * 0.07f, Offset(w * 0.68f, h * 0.42f), style = st)
            line(0.32f, 0.31f, 0.32f, 0.67f)
            val p = Path(); p.moveTo(w * 0.32f, h * 0.38f); p.quadraticTo(w * 0.32f, h * 0.46f, w * 0.62f, h * 0.44f)
            drawPath(p, color, style = st)
        }
        Glyph.DOC -> {
            val p = Path()
            p.moveTo(w * 0.26f, h * 0.12f); p.lineTo(w * 0.60f, h * 0.12f); p.lineTo(w * 0.76f, h * 0.28f)
            p.lineTo(w * 0.76f, h * 0.88f); p.lineTo(w * 0.26f, h * 0.88f); p.close()
            drawPath(p, color, style = st)
            line(0.60f, 0.12f, 0.60f, 0.28f); line(0.60f, 0.28f, 0.76f, 0.28f)
            line(0.36f, 0.48f, 0.66f, 0.48f); line(0.36f, 0.62f, 0.66f, 0.62f); line(0.36f, 0.76f, 0.56f, 0.76f)
        }
        Glyph.PENCIL -> {
            val p = Path()
            p.moveTo(w * 0.22f, h * 0.78f); p.lineTo(w * 0.28f, h * 0.60f); p.lineTo(w * 0.66f, h * 0.22f)
            p.lineTo(w * 0.78f, h * 0.34f); p.lineTo(w * 0.40f, h * 0.72f); p.close()
            drawPath(p, color, style = st)
            line(0.60f, 0.28f, 0.72f, 0.40f)
        }
        Glyph.PIN -> {
            drawCircle(color, w * 0.16f, Offset(w * 0.50f, h * 0.38f), style = st)
            drawCircle(color, w * 0.05f, Offset(w * 0.50f, h * 0.38f))
            line(0.40f, 0.50f, 0.50f, 0.86f); line(0.60f, 0.50f, 0.50f, 0.86f)
        }
        Glyph.SUN -> {
            drawCircle(color, w * 0.16f, Offset(w * 0.50f, h * 0.50f), style = st)
            for (i in 0 until 8) {
                val a = Math.toRadians((i * 45).toDouble())
                val c = cos(a).toFloat(); val s = sin(a).toFloat()
                line(0.50f + c * 0.26f, 0.50f + s * 0.26f, 0.50f + c * 0.38f, 0.50f + s * 0.38f)
            }
        }
        Glyph.DEEP -> {
            // 생각이 깊어지는 나선 (겹겹이 말려 들어가는 생각)
            val p = Path()
            val cx = w * 0.50f; val cy = h * 0.50f
            val steps = 64
            for (i in 0..steps) {
                val f = i / steps.toFloat()
                val a = f * 2.1f * 2f * PI.toFloat()
                val r = w * (0.05f + 0.37f * f)
                val x = cx + r * cos(a); val y = cy + r * sin(a)
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            drawPath(p, color, style = st)
        }
        Glyph.RESEARCH -> {
            // 1.0.32 — 심층리서치: 돋보기 안에 문서 줄 (검색보다 깊이 읽는 느낌)
            drawCircle(color, w * 0.25f, Offset(w * 0.42f, h * 0.42f), style = st)
            line(0.61f, 0.61f, 0.84f, 0.84f)
            line(0.32f, 0.36f, 0.50f, 0.36f)
            line(0.32f, 0.45f, 0.47f, 0.45f)
            line(0.32f, 0.54f, 0.42f, 0.54f)
        }
        Glyph.TEAM -> {
            // 1.0.34 — 멀티 에이전트 협업실: 세 에이전트(머리 + 어깨)가 나란히 모인 팀
            drawCircle(color, w * 0.095f, Offset(w * 0.50f, h * 0.24f), style = st)
            drawArc(color, 0f, 180f, false, Offset(w * 0.34f, h * 0.36f), Size(w * 0.32f, h * 0.36f), style = st)
            drawCircle(color, w * 0.075f, Offset(w * 0.20f, h * 0.42f), style = st)
            drawCircle(color, w * 0.075f, Offset(w * 0.80f, h * 0.42f), style = st)
            drawArc(color, 0f, 180f, false, Offset(w * 0.07f, h * 0.52f), Size(w * 0.26f, h * 0.28f), style = st)
            drawArc(color, 0f, 180f, false, Offset(w * 0.67f, h * 0.52f), Size(w * 0.26f, h * 0.28f), style = st)
            // 가운데 에이전트와 양쪽을 잇는 연결선
            line(0.36f, 0.52f, 0.24f, 0.60f)
            line(0.64f, 0.52f, 0.76f, 0.60f)
        }
        Glyph.REPLY -> {
            // 1.0.43 — 왼쪽으로 굽어 꺾이는 답장 화살표
            val p = Path()
            p.moveTo(w * 0.22f, h * 0.42f)
            p.lineTo(w * 0.62f, h * 0.42f)
            p.quadraticTo(w * 0.84f, h * 0.42f, w * 0.84f, h * 0.62f)
            p.quadraticTo(w * 0.84f, h * 0.80f, w * 0.62f, h * 0.80f)
            p.lineTo(w * 0.40f, h * 0.80f)
            drawPath(p, color, style = st)
            line(0.24f, 0.42f, 0.42f, 0.24f)
            line(0.24f, 0.42f, 0.42f, 0.60f)
        }
        Glyph.REACTION -> {
            // 1.0.43 — 웃는 얼굴 (이모지 리액션)
            drawCircle(color, w * 0.36f, Offset(w * 0.50f, h * 0.50f), style = st)
            drawCircle(color, w * 0.045f, Offset(w * 0.38f, h * 0.42f))
            drawCircle(color, w * 0.045f, Offset(w * 0.62f, h * 0.42f))
            drawArc(color, 20f, 140f, false, Offset(w * 0.34f, h * 0.46f), Size(w * 0.32f, h * 0.26f), style = st)
        }
        Glyph.SOUND -> {
            // 1.0.53 — 음성 읽기 켜짐: 스피커 + 소리 물결
            val p = Path()
            p.moveTo(w * 0.16f, h * 0.38f); p.lineTo(w * 0.32f, h * 0.38f); p.lineTo(w * 0.54f, h * 0.18f)
            p.lineTo(w * 0.54f, h * 0.82f); p.lineTo(w * 0.32f, h * 0.62f); p.lineTo(w * 0.16f, h * 0.62f); p.close()
            drawPath(p, color, style = st)
            drawArc(color, -40f, 80f, false, Offset(w * 0.50f, h * 0.34f), Size(w * 0.28f, h * 0.32f), style = st)
            drawArc(color, -40f, 80f, false, Offset(w * 0.50f, h * 0.22f), Size(w * 0.44f, h * 0.56f), style = st)
        }
        Glyph.SOUND_OFF -> {
            // 1.0.53 — 음성 읽기 꺼짐: 스피커 + 닫기 선
            val p = Path()
            p.moveTo(w * 0.16f, h * 0.38f); p.lineTo(w * 0.32f, h * 0.38f); p.lineTo(w * 0.54f, h * 0.18f)
            p.lineTo(w * 0.54f, h * 0.82f); p.lineTo(w * 0.32f, h * 0.62f); p.lineTo(w * 0.16f, h * 0.62f); p.close()
            drawPath(p, color, style = st)
            line(0.66f, 0.36f, 0.86f, 0.64f)
            line(0.86f, 0.36f, 0.66f, 0.64f)
        }
    }
}

/** 빙글 도는 고리 (작업 중 표시). [phase] 는 0~1 로 한 바퀴. */
fun DrawScope.drawSpinner(color: Color, phase: Float, sw: Float) {
    val sweep = 110f + 50f * sin(phase * 2f * PI.toFloat())
    val start = phase * 360f
    drawCircle(color.copy(alpha = 0.16f), size.minDimension / 2 - sw, style = Stroke(sw))
    drawArc(
        color, start, sweep, false,
        Offset(sw, sw), Size(size.width - sw * 2, size.height - sw * 2),
        style = Stroke(sw, cap = StrokeCap.Round)
    )
    val a = Math.toRadians((start + sweep).toDouble())
    val r = size.minDimension / 2 - sw
    drawCircle(Color.White, sw * 0.7f, Offset(size.width / 2 + r * cos(a).toFloat(), size.height / 2 + r * sin(a).toFloat()))
}
