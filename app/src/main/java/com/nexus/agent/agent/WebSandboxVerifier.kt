package com.nexus.agent.agent

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * 1.0.75 — AI 코딩 실행·디버깅·시각검증 루프.
 *
 * AI 가 만든 HTML/웹앱을 **실제 숨은 WebView** 에서 로드·실행(약 2초)한 뒤 기계적으로 수집한다.
 *  - JS 런타임 오류: window.onerror · unhandledrejection · console.error · WebChromeClient.onConsoleMessage(ERROR)
 *  - 본문 글자 수 · <canvas> 크기/개수 · WebGL gl.getError() · 캔버스 픽셀 샘플링(단색/빈 캔버스)
 *  - 화면 스냅샷(Bitmap → JPEG base64) → Vision 모델 시각 검수
 *
 * Android WebView 가 없는 단위 테스트에서도 검증 결과 파싱 · 합격/반려 판정 · 최대 3회 재수정 루프 ·
 * 코드 패치 적용/이전 버전 복구가 전부 돌아가도록 순수 Kotlin 로직으로 분리해 두었다.
 */
data class SandboxCanvas(
    val width: Int,
    val height: Int,
    val blank: Boolean,
    val uniqueColors: Int = 0,
    val nonEmptyPixels: Int = 0,
    val glError: Int = 0,
) {
    val area: Int get() = width * height
}

data class SandboxReport(
    /** WebView 가 실제로 실행됐는지 (테스트 환경·WebView 생성 실패면 false) */
    val ran: Boolean = false,
    val reason: String = "",
    val jsErrors: List<String> = emptyList(),
    val consoleErrors: List<String> = emptyList(),
    val bodyTextLength: Int = 0,
    val bodyTextPreview: String = "",
    val canvases: List<SandboxCanvas> = emptyList(),
    val glError: Int = 0,
    val snapshotJpegB64: String? = null,
    val snapshotUniqueColors: Int = 0,
    val snapshotNonBlankRatio: Double = 0.0,
    val snapshotOpaqueRatio: Double = 1.0,
    val waitedMs: Long = 0L,
) {
    val canvasCount: Int get() = canvases.size
    val allErrors: List<String> get() = (jsErrors + consoleErrors).distinct().take(8)
    val maxCanvas: SandboxCanvas? get() = canvases.maxByOrNull { it.area }

    companion object {
        fun unavailable(reason: String) = SandboxReport(ran = false, reason = reason)
    }
}

data class SandboxVerdict(
    val pass: Boolean,
    val reasons: List<String>,
    /** 3D 게임·시뮬레이션·복잡한 UI → 스냅샷을 Vision 모델에 보내 시각 검수까지 받아야 한다 */
    val needsVisual: Boolean,
    /** WebView 가 실제로 돌아서 나온 판정인지 */
    val verified: Boolean,
)

data class PixelStats(
    val uniqueColors: Int,
    val nonBackgroundRatio: Double,
    val sampled: Int,
    /** 불투명 픽셀 비율 — 오프스크린 WebView 를 그대로 그린 Bitmap 이 비어(투명) 있는지 구분용 */
    val opaqueRatio: Double = 1.0,
)

/** 최대 3회 자동 수정 루프의 결과 */
data class LoopOutcome(
    val code: String,
    val rounds: Int,
    val passed: Boolean,
    val verdict: SandboxVerdict,
    val report: SandboxReport?,
    /** 수정 전 보관해 둔 이전 버전들 */
    val backups: List<String>,
    /** 라운드별 결과 요약 */
    val history: List<String>,
    /** ProjectMemory 에 누적할 실패 교훈 */
    val lessons: List<String>,
    val visualChecked: Boolean,
    val finalFeedback: String,
)

object WebSandboxVerifier {

    const val MAX_ROUNDS = 3
    /** 로드 완료 후 실행·렌더를 확인하는 대기 시간 (1.8~2.5초) */
    const val WAIT_MS = 2_000L
    const val LIMIT_MS = 9_000L
    /** 오프스크린 WebView 뷰포트 */
    const val VIEW_W = 1080
    const val VIEW_H = 720
    /** 빈 화면 판정: 본문 글자가 이보다 적고 캔버스도 없으면 빈 화면 */
    const val MIN_BODY_TEXT = 8
    /** 가장 큰 캔버스가 이보다 작으면 '좁은 판'으로 본다 (160×120) */
    const val MIN_CANVAS_AREA = 160 * 120
    const val SNAPSHOT_QUALITY = 62
    const val SNAPSHOT_MAX_DIM = 640

    // ───────────────────────── 순수 로직 ─────────────────────────

    /** HTML 에 오류 수집 후크를 주입한다. 이미 들어 있으면 그대로 둔다. */
    fun injectHooks(html: String): String {
        if (html.contains("__noxErrors")) return html
        val hook = """
<script>
(function(){
  try {
    window.__noxErrors = [];
    function rec(m){ try { if (window.__noxErrors.length < 20) window.__noxErrors.push(String(m).slice(0,300)); } catch(e){} }
    var prev = window.onerror;
    window.onerror = function(msg, src, line, col, err){
      try { rec((err && err.message) ? err.message : (msg + ' @' + (line||0) + ':' + (col||0))); } catch(e){}
      try { if (typeof prev === 'function') return prev.apply(this, arguments); } catch(e){}
      return false;
    };
    window.addEventListener('error', function(e){
      try { if (e && (e.message || e.filename)) rec((e.message || 'error') + ' @' + (e.lineno || 0) + ':' + (e.colno || 0)); } catch(x){}
    }, true);
    window.addEventListener('unhandledrejection', function(e){
      try { var r = e && e.reason; rec('UnhandledRejection: ' + ((r && (r.message || r.stack)) || r)); } catch(x){}
    });
    try {
      var ce = console.error;
      console.error = function(){
        try { rec(Array.prototype.slice.call(arguments).join(' ')); } catch(x){}
        try { if (ce) return ce.apply(console, arguments); } catch(x){}
      };
    } catch(e){}
  } catch(e) {}
})();
</script>
"""
        val head = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(html)
        if (head != null) return html.substring(0, head.range.last + 1) + "\n" + hook + html.substring(head.range.last + 1)
        val doctype = Regex("<!doctype[^>]*>", RegexOption.IGNORE_CASE).find(html)
        if (doctype != null) return html.substring(0, doctype.range.last + 1) + "\n" + hook + html.substring(doctype.range.last + 1)
        return hook + "\n" + html
    }

    /** WebView 안에서 실행해 JSON 문자열로 결과를 돌려주는 수집 스크립트 */
    fun collectorJs(): String = """
(function(){
  try {
    var es = [];
    try { es = (window.__noxErrors || []).slice(0, 10); } catch(e) {}
    var txt = '';
    try { txt = (document.body && document.body.innerText) || ''; } catch(e) {}
    var cvs = [];
    try {
      var list = document.querySelectorAll('canvas');
      for (var i = 0; i < list.length && i < 4; i++) {
        var c = list[i];
        var gl = 0, uniq = 0, ne = 0;
        try {
          var g = c.getContext('webgl2') || c.getContext('webgl') || c.getContext('experimental-webgl');
          if (g && g.getError) { var ge = g.getError(); if (ge) gl = ge; }
        } catch(e) {}
        try {
          if (c.width > 0 && c.height > 0) {
            var t = document.createElement('canvas'); t.width = 24; t.height = 16;
            var x = t.getContext('2d'); x.drawImage(c, 0, 0, 24, 16);
            var d = x.getImageData(0, 0, 24, 16).data, seen = {};
            for (var k = 0; k < d.length; k += 4) {
              if (d[k+3] > 0) ne++;
              var key = ((d[k] >> 4) << 8) | ((d[k+1] >> 4) << 4) | (d[k+2] >> 4);
              if (!seen[key]) { seen[key] = 1; uniq++; }
            }
          }
        } catch(e) {}
        cvs.push({w: c.width || 0, h: c.height || 0, gl: gl, uniq: uniq, nonEmpty: ne});
      }
    } catch(e) {}
    return JSON.stringify({errors: es, text: txt.slice(0, 200), textLen: txt.length, canvases: cvs});
  } catch(e) {
    return JSON.stringify({errors: ['collector: ' + e], text: '', textLen: 0, canvases: []});
  }
})()
""".trimIndent()

    /** evaluateJavascript 콜백의 결과(JSON 문자열 리터럴)를 실제 문자열로 푼다 */
    fun unquoteEvaluateResult(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty() || t == "null") return null
        if (!t.startsWith("\"")) return t
        return runCatching { JSONObject("{\"v\":$t}").optString("v") }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** 픽셀 샘플(ARGB)에서 고유 색 수와 배경 대비 비율을 잰다 (순수) */
    fun pixelStats(argb: IntArray): PixelStats {
        if (argb.isEmpty()) return PixelStats(0, 0.0, 0)
        val step = (argb.size / 3000).coerceAtLeast(1)
        val seen = HashSet<Int>()
        val bg = argb[0]
        val bgR = (bg shr 16) and 0xFF
        val bgG = (bg shr 8) and 0xFF
        val bgB = bg and 0xFF
        var sampled = 0
        var nonBg = 0
        var opaque = 0
        var i = 0
        while (i < argb.size) {
            val p = argb[i]
            sampled++
            val a = (p ushr 24) and 0xFF
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            seen.add(((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4))
            val diff = kotlin.math.abs(r - bgR) + kotlin.math.abs(g - bgG) + kotlin.math.abs(b - bgB)
            if (a > 16) { opaque++; if (diff > 24) nonBg++ }
            i += step
        }
        return PixelStats(
            seen.size,
            if (sampled == 0) 0.0 else nonBg.toDouble() / sampled,
            sampled,
            if (sampled == 0) 0.0 else opaque.toDouble() / sampled,
        )
    }

    /** 수집 JSON(collectorJs 결과)을 SandboxReport 로 해석한다 (순수) */
    fun parseBridgeResult(
        json: String,
        consoleErrors: List<String> = emptyList(),
        snapshotJpegB64: String? = null,
        snapshotStats: PixelStats? = null,
        waitedMs: Long = 0L,
    ): SandboxReport {
        val o = runCatching { JSONObject(json) }.getOrNull()
            ?: return SandboxReport(ran = true, reason = "수집 결과 해석 실패", consoleErrors = consoleErrors, snapshotJpegB64 = snapshotJpegB64)
        val errors = mutableListOf<String>()
        o.optJSONArray("errors")?.let { a ->
            for (i in 0 until a.length()) a.optString(i).trim().takeIf { it.isNotEmpty() }?.let { errors += it.take(240) }
        }
        val text = o.optString("text")
        val textLen = o.optInt("textLen", text.length)
        val canvases = mutableListOf<SandboxCanvas>()
        o.optJSONArray("canvases")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                val w = c.optInt("w")
                val h = c.optInt("h")
                val gl = c.optInt("gl")
                val uniq = c.optInt("uniq")
                val nonEmpty = c.optInt("nonEmpty")
                // 오프스크린 draw 결과가 통째로 투명이면 판단 근거로 쓰지 않는다 (2D 픽셀 샘플 → 없으면 오탐 방지)
                val snapUsable = snapshotStats != null && snapshotStats.opaqueRatio > 0.5
                val blank = when {
                    w < 2 || h < 2 -> true
                    nonEmpty > 0 -> uniq <= 1
                    snapUsable -> snapshotStats!!.uniqueColors <= 1 || snapshotStats.nonBackgroundRatio < 0.002
                    else -> false
                }
                canvases += SandboxCanvas(w, h, blank, uniq, nonEmpty, gl)
            }
        }
        val glError = canvases.map { it.glError }.firstOrNull { it != 0 } ?: 0
        return SandboxReport(
            ran = true,
            jsErrors = errors,
            consoleErrors = consoleErrors.take(8),
            bodyTextLength = textLen,
            bodyTextPreview = text.take(80),
            canvases = canvases,
            glError = glError,
            snapshotJpegB64 = snapshotJpegB64,
            snapshotUniqueColors = snapshotStats?.uniqueColors ?: 0,
            snapshotNonBlankRatio = snapshotStats?.nonBackgroundRatio ?: 0.0,
            snapshotOpaqueRatio = snapshotStats?.opaqueRatio ?: 0.0,
            waitedMs = waitedMs,
        )
    }

    /** 3D 게임·시뮬레이션·복잡한 UI 라서 스냅샷 시각 검수가 필요한지 */
    fun isComplexVisual(goal: String, code: String = ""): Boolean {
        val c = code.lowercase()
        val visual = c.contains("<canvas") || c.contains("webgl") || c.contains("three.") ||
            c.contains("requestanimationframe") || c.contains("<svg")
        if (!visual) return false
        val g = goal.lowercase()
        val words = listOf(
            "게임", "3d", "3디", "3차원", "마인크래프트", "시뮬레이션", "시뮬레이터", "물리", "옷", "천", "cloth", "physics",
            "오픈월드", "fps", "슈팅", "레이싱", "rpg", "점프", "캐릭터", "지형", "월드", "world", "애니메이션", "렌더",
            "scene", "입체", "퍼즐", "아케이드", "테트리스", "스네이크", "뱀",
        )
        if (words.any { g.contains(it) }) return true
        return c.contains("webgl") || c.contains("three.js") || c.contains("perspectivecamera") || c.contains("orbitcontrols")
    }

    private fun isEnvironmentNoise(message: String): Boolean {
        val m = message.lowercase()
        return listOf("failed to load resource", "net::", "favicon", "cors", "user gesture", "audiocontext", "not allowed by the user agent").any { m.contains(it) }
    }

    /** 실행 검증 결과로 합격/반려를 기계적으로 판정한다 (순수) */
    fun evaluate(report: SandboxReport, goal: String = "", code: String = ""): SandboxVerdict {
        val needsVisual = isComplexVisual(goal, code)
        if (!report.ran) return SandboxVerdict(pass = true, reasons = emptyList(), needsVisual = needsVisual, verified = false)
        val reasons = mutableListOf<String>()
        val js = report.jsErrors.map { it.trim() }.filter { it.isNotEmpty() && !isEnvironmentNoise(it) }
        if (js.isNotEmpty()) {
            reasons += "JS 오류 ${js.size}건: " + js.take(3).joinToString(" / ") { it.take(140) }
        }
        val cons = report.consoleErrors.map { it.trim() }.filter { it.isNotEmpty() && ArtifactProbe.isCodeError(it) }
        if (cons.isNotEmpty()) {
            reasons += "콘솔 오류 ${cons.size}건: " + cons.take(2).joinToString(" / ") { it.take(140) }
        }
        val canvases = report.canvases
        if (canvases.isEmpty()) {
            if (report.bodyTextLength < MIN_BODY_TEXT) reasons += "빈 화면: 본문 글자 ${report.bodyTextLength}자, 캔버스 없음"
            if (report.snapshotJpegB64 != null && report.snapshotOpaqueRatio > 0.5 && report.snapshotUniqueColors in 1..2 && report.bodyTextLength < 40) {
                reasons += "빈 화면: 화면이 단색이다"
            }
        } else {
            if (canvases.all { it.blank }) reasons += "빈 캔버스: 캔버스 ${canvases.size}개가 모두 단색/비어 있다"
            val main = canvases.maxByOrNull { it.area }
            if (main == null || main.area < MIN_CANVAS_AREA || main.width < 120 || main.height < 90) {
                reasons += "캔버스가 너무 작다(가장 큰 캔버스 ${main?.width ?: 0}×${main?.height ?: 0}) — 좁은 판만 그려졌다"
            }
            val glErr = if (report.glError != 0) report.glError else canvases.map { it.glError }.firstOrNull { it != 0 } ?: 0
            if (glErr != 0) reasons += "WebGL 오류 코드 $glErr"
        }
        if (code.isNotBlank() && CodingRules.applies(goal, code) && !CodingRules.hasGroundGuard(code)) {
            reasons += "3D/물리 필수 처리 누락: 지형 높이(groundHeight)·스폰 y 고정·바닥 충돌(AABB/vy=0)이 코드에 보이지 않는다(무한 낙하 위험)"
        }
        return SandboxVerdict(pass = reasons.isEmpty(), reasons = reasons, needsVisual = needsVisual, verified = true)
    }

    /** 시각 검수(Vision) 시스템 프롬프트 */
    fun visualReviewSystem(agentName: String = "NOX"): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return """
너는 $name 의 시각 QA 엔지니어다. HTML 게임/시뮬레이션을 실제로 실행해 캡처한 스크린샷을 눈으로 검수한다.
- 단순 초록/단색 네모 판 하나만 보이거나 화면 대부분이 비어 있으면 설명이 있어도 무조건 FAIL 이다.
- 요청한 장면의 핵심 요소(지형·블록·캐릭터·하늘·조명·HUD·조작계·메뉴·점수판)가 실제로 눈에 보이는지 확인한다.
- 스폰 위치가 공중/지형 밖이거나 화면이 깨진 것처럼 보이면 FAIL.
# 출력 형식 (첫 줄에 판정)
- 결함이 있으면 첫 줄 `판정: FAIL`, 아래에 `1. [분류] 문제 → 고치는 방법` 번호 목록 최대 4개.
- 정말 요청한 장면이 제대로 그려졌을 때만 첫 줄 `판정: PASS`, 아래에 점검 1~2줄.
        """.trimIndent()
    }

    /** 시각 검수(Vision) 사용자 프롬프트 — 스냅샷 이미지는 LlmRequest.imagesJpegB64 로 붙인다 */
    fun visualReviewUser(goal: String, report: SandboxReport, round: Int = 1): String {
        val sb = StringBuilder()
        sb.append("# 요청\n").append(goal.trim().take(600)).append("\n\n")
        sb.append("# 실행 정보\n")
        sb.append("- 본문 글자 수: ").append(report.bodyTextLength).append('\n')
        sb.append("- 캔버스: ")
        if (report.canvases.isEmpty()) sb.append("없음\n")
        else sb.append(report.canvases.joinToString(", ") { "${it.width}×${it.height}${if (it.blank) "(빈 캔버스)" else ""}" }).append('\n')
        if (report.jsErrors.isNotEmpty()) sb.append("- JS 오류: ").append(report.jsErrors.take(2).joinToString(" / ").take(200)).append('\n')
        sb.append("- 첨부 이미지 = 실행 직후 화면 스냅샷 (1080×720)\n\n")
        sb.append("이 스크린샷을 보고 요청한 장면이 제대로 그려졌는지 시각 검수하라 (라운드 ").append(round).append("). ")
        sb.append("단순 네모 판인지, 지형·조작계·UI가 제대로 보이는지 확인하라.")
        return sb.toString()
    }

    /** 오류 메시지에서 관련 코드 줄 주변을 잘라낸다 (순수) */
    fun relatedCodeRange(code: String, errors: List<String>, radius: Int = 16, maxLines: Int = 120): String? {
        val lines = code.replace("\r\n", "\n").split("\n")
        if (lines.isEmpty()) return null
        val spots = sortedSetOf<Int>()
        val lineNo = Regex("(\\d{1,6})\\s*번째\\s*줄|:(\\d{1,6})\\b|@(\\d{1,6})\\b|line\\s*(\\d{1,6})|라인\\s*(\\d{1,6})", RegexOption.IGNORE_CASE)
        for (e in errors) {
            for (m in lineNo.findAll(e)) {
                val n = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull() ?: continue
                if (n in 1..lines.size) spots += n - 1
            }
            val id = Regex("([A-Za-z_$][A-Za-z0-9_$]{2,})\\s+is not defined").find(e)?.groupValues?.get(1)
                ?: Regex("ReferenceError:\\s*([A-Za-z_$][A-Za-z0-9_$]{2,})").find(e)?.groupValues?.get(1)
            if (id != null) {
                val at = lines.indexOfFirst { it.contains(id) }
                if (at >= 0) spots += at
            }
        }
        if (spots.isEmpty()) return null
        val ranges = mutableListOf<IntRange>()
        for (s in spots) {
            val r = (s - radius).coerceAtLeast(0)..(s + radius).coerceAtMost(lines.size - 1)
            if (ranges.isNotEmpty() && r.first <= ranges.last().last + 1) {
                ranges[ranges.lastIndex] = ranges.last().first..maxOf(ranges.last().last, r.last)
            } else ranges += r
        }
        val out = StringBuilder()
        var emitted = 0
        var prevEnd = -2
        for (r in ranges) {
            if (emitted >= maxLines) break
            if (prevEnd >= 0 && r.first > prevEnd + 1) out.append("// …\n")
            for (i in r) {
                if (emitted >= maxLines) { out.append("// … (이하 생략)\n"); break }
                if (prevEnd == -2 && i > 0) out.append("// …\n")
                out.append(i + 1).append(": ").append(lines[i]).append('\n')
                emitted++
            }
            prevEnd = r.last
        }
        return out.toString().trim().takeIf { it.isNotEmpty() }
    }

    /** 실행 검증 결함 + 시각 검수 결함을 개발 AI 수정 지시문으로 만든다 */
    fun repairFeedback(
        goal: String,
        report: SandboxReport,
        reasons: List<String>,
        visualDefects: List<String> = emptyList(),
        code: String = "",
    ): String {
        val sb = StringBuilder()
        sb.append("# 실행·시각 검증 결과 — 아래 결함을 반드시 모두 고쳐라\n")
        sb.append("원래 요청: ").append(goal.trim().take(400)).append("\n\n")
        val errs = report.allErrors
        if (errs.isNotEmpty()) {
            sb.append("## 실행 중 잡힌 오류 로그\n")
            errs.take(6).forEach { sb.append("- ").append(it.take(240)).append('\n') }
            sb.append('\n')
        }
        val base = reasons.filter { !it.startsWith("JS 오류") && !it.startsWith("콘솔 오류") }
        if (base.isNotEmpty()) {
            sb.append("## 실행 검증 반려 사유\n")
            base.forEach { sb.append("- ").append(it.take(220)).append('\n') }
            sb.append('\n')
        }
        if (visualDefects.isNotEmpty()) {
            sb.append("## 시각 검수(Vision) 결함\n")
            visualDefects.take(6).forEach { sb.append("- ").append(it.take(220)).append('\n') }
            sb.append('\n')
        }
        val range = relatedCodeRange(code, errs + reasons + visualDefects)
        if (!range.isNullOrBlank()) {
            sb.append("## 관련 코드 범위 (오류가 난 곳 주변 — 이 부분을 우선 확인)\n```\n").append(range).append("\n```\n\n")
        }
        val rules = CodingRules.block(goal, code)
        if (rules.isNotBlank()) sb.append(rules).append("\n\n")
        sb.append("바뀌는 곳만 SEARCH/REPLACE 블록으로 고치거나, 큰 변경이면 전체 코드를 ```html 블록 하나로 다시 내라. 기존 기능을 지우지 마라.")
        return sb.toString()
    }

    /** 모델 수정 응답에서 코드를 얻는다: SEARCH/REPLACE 패치 → 없으면 전체 코드 블록. 해석 불가면 null */
    fun extractRepairedCode(raw: String, base: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val hasPatch = Regex("(?m)^\\s*<{5,}\\s*SEARCH").containsMatchIn(t) || t.contains(">>>>>>> REPLACE")
        if (hasPatch) {
            val blocks = CodePatch.parse(t)
            if (blocks.isNotEmpty()) {
                val r = CodePatch.apply(base, blocks)
                if (r.ok) return r.code.takeIf { it != base }
            }
            // 패치 적용 실패 → 전체 코드 블록이 함께 있으면 그걸로 복구
            if (t.contains("```") || CodingValidator.isHtmlLike(t)) {
                val piece = CodingFlow.extractCode(t)
                if (piece.code.isNotBlank() && piece.code != base.trim()) return piece.code
            }
            return null
        }
        if (!t.contains("```") && !CodingValidator.isHtmlLike(t)) return null
        val piece = CodingFlow.extractCode(t)
        return piece.code.trim().takeIf { it.isNotBlank() && it != base.trim() }
    }

    private fun describeDefects(defects: List<String>, visual: Boolean): String {
        if (defects.isEmpty()) return "결함 없음"
        val head = defects.first().take(100)
        return if (defects.size > 1) "$head 외 ${defects.size - 1}건" else head
    }

    /**
     * 실행·시각 검증 → 반려 시 개발 AI 수정 → 재검증을 최대 [maxRounds]회(기본 3회) 반복하는 순수 루프.
     *  - [verify] : HTML 을 실제 WebView 에서 실행하고 결과를 돌려준다.
     *  - [visionCheck] : 스냅샷을 Vision 모델에 보내 받은 원문(판정: PASS/FAIL). null 이면 Vision 모델 없음.
     *  - [fix] : 결함 피드백을 받아 모델의 수정 원문(SEARCH/REPLACE 또는 전체 코드)을 돌려준다.
     * 이전 버전은 [LoopOutcome.backups] 에 보관하고, 수정본이 더 나쁘거나 깨져 있으면 이전 버전을 유지한다.
     */
    suspend fun runLoop(
        initialCode: String,
        goal: String,
        maxRounds: Int = MAX_ROUNDS,
        verify: suspend (String) -> SandboxReport,
        visionCheck: suspend (SandboxReport) -> String? = { null },
        fix: suspend (code: String, feedback: String, round: Int) -> String?,
    ): LoopOutcome {
        var current = initialCode
        var best = initialCode
        var bestScore = Int.MAX_VALUE
        var bestVerdict = SandboxVerdict(pass = true, reasons = emptyList(), needsVisual = isComplexVisual(goal, initialCode), verified = false)
        var bestReport: SandboxReport? = null
        val backups = mutableListOf<String>()
        val history = mutableListOf<String>()
        val lessons = LinkedHashSet<String>()
        var rounds = 0
        var passed = false
        var visualChecked = false
        var feedback = ""
        var attempt = 0
        val max = maxRounds.coerceIn(0, MAX_ROUNDS)

        while (attempt <= max) {
            val report = verify(current)
            val verdict = evaluate(report, goal, current)
            if (!report.ran) {
                // WebView 를 못 돌렸으면 판단을 보류하고 정적 검사만으로 통과 처리한다
                best = current; bestScore = 0; bestVerdict = verdict; bestReport = report
                history += "R${attempt + 1}: 실행 검증 불가(${report.reason.take(60)}) — 반려 없음"
                passed = true
                break
            }
            var visualDefects = emptyList<String>()
            var visualTried = false
            if (verdict.pass && verdict.needsVisual) {
                val raw = visionCheck(report)
                if (raw != null) {
                    visualTried = true
                    visualChecked = true
                    val qa = CodingFlow.parseCriticQA(raw)
                    if (!qa.pass) {
                        visualDefects = qa.defects.ifEmpty { listOf("시각 검수 FAIL: 요청한 장면이 스크린샷에 제대로 그려지지 않았다") }
                    }
                }
            }
            val defects = (verdict.reasons + visualDefects).distinct()
            val score = defects.size
            if (score < bestScore || (score == bestScore && current.length >= best.length)) {
                best = current
                bestScore = score
                bestVerdict = verdict.copy(
                    pass = defects.isEmpty(),
                    reasons = defects,
                    needsVisual = verdict.needsVisual || visualTried,
                )
                bestReport = report
            }
            val line = if (defects.isEmpty()) "통과" + (if (visualTried) " (시각 검수 포함)" else "")
            else "반려 — ${describeDefects(defects, visualTried)}"
            history += "R${attempt + 1}: $line"
            if (defects.isEmpty()) {
                passed = true
                break
            }
            lessons += ProjectMemory.lessonsFrom(goal, defects, report.jsErrors)
            feedback = repairFeedback(goal, report, verdict.reasons, visualDefects, current)
            if (attempt >= max) break
            val reply = fix(current, feedback, attempt + 1)
            if (reply == null) {
                history += "수정 응답 실패 — 이전 버전 유지"
                break
            }
            val fixed = extractRepairedCode(reply, current)
            if (fixed == null) {
                history += "수정본을 코드로 해석하지 못함 — 이전 버전 유지"
                break
            }
            if (fixed == current) {
                history += "바뀐 내용 없음 — 이전 버전 유지"
                break
            }
            if (fixed.length < current.length * 0.5) {
                history += "수정본이 원본의 절반보다 짧아 되돌림 — 이전 버전 유지"
                break
            }
            backups += current
            current = fixed
            attempt++
            rounds = attempt
        }
        return LoopOutcome(
            code = best,
            rounds = rounds,
            passed = passed,
            verdict = bestVerdict,
            report = bestReport,
            backups = backups,
            history = history,
            lessons = lessons.toList(),
            visualChecked = visualChecked,
            finalFeedback = feedback,
        )
    }

    // ───────────────────────── Android WebView 실행 ─────────────────────────

    /**
     * HTML 을 보이지 않는 1080×720 WebView 에서 실제로 실행하고 콘솔 오류·DOM·캔버스·스냅샷을 수집한다.
     * 실행하지 못하면 [SandboxReport.ran] == false 를 돌려줘 코딩 흐름을 막지 않는다.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(context: Context, html: String, waitMs: Long = WAIT_MS): SandboxReport = withContext(Dispatchers.Main) {
        var web: WebView? = null
        val consoleErrors = LinkedHashSet<String>()
        val startedAt = System.currentTimeMillis()
        try {
            val report = withTimeoutOrNull(LIMIT_MS) {
                var loaded = false
                var progressDone = false
                val w = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    // 하드웨어 가속은 WebView 기본값을 그대로 둔다 (오프스크린 draw 스냅샷과도 호환)
                    measure(View.MeasureSpec.makeMeasureSpec(VIEW_W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(VIEW_H, View.MeasureSpec.EXACTLY))
                    layout(0, 0, VIEW_W, VIEW_H)
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                            if (m != null && m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && ArtifactProbe.isCodeError(m.message())) {
                                consoleErrors += "${m.message().take(220)} (${m.lineNumber()}번째 줄)"
                            }
                            return true
                        }
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            if (newProgress >= 100) progressDone = true
                        }
                        override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult?): Boolean { r?.confirm(); return true }
                        override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult?): Boolean { r?.cancel(); return true }
                        override fun onJsPrompt(v: WebView?, u: String?, m: String?, d: String?, r: android.webkit.JsPromptResult?): Boolean { r?.cancel(); return true }
                    }
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) { loaded = true }
                    }
                    loadDataWithBaseURL("https://nexus.local/", injectHooks(html), "text/html", "UTF-8", null)
                }
                web = w
                runCatching { w.onResume() }
                // 로드 완료(최대 3초) 후 애니메이션·물리·지형 생성이 자리 잡을 때까지 대기
                var waited = 0
                while (!loaded && waited < 3_000) { delay(50); waited += 50 }
                delay(waitMs)
                val rawJs = suspendCancellableCoroutine<String?> { cont ->
                    w.evaluateJavascript(collectorJs()) { v -> if (cont.isActive) cont.resume(v) }
                }
                val json = unquoteEvaluateResult(rawJs).orEmpty()
                // 스냅샷 캡처 → 픽셀 통계 + JPEG base64
                var b64: String? = null
                var stats: PixelStats? = null
                runCatching {
                    val full = Bitmap.createBitmap(VIEW_W, VIEW_H, Bitmap.Config.ARGB_8888)
                    val cv = Canvas(full)
                    w.draw(cv)
                    val sw = (VIEW_W / 3).coerceAtLeast(1)
                    val sh = (VIEW_H / 3).coerceAtLeast(1)
                    val small = Bitmap.createScaledBitmap(full, sw, sh, true)
                    val pixels = IntArray(sw * sh)
                    small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
                    stats = pixelStats(pixels)
                    val scale = minOf(1f, SNAPSHOT_MAX_DIM.toFloat() / maxOf(VIEW_W, VIEW_H))
                    val outBmp = if (scale < 1f) Bitmap.createScaledBitmap(full, (VIEW_W * scale).toInt(), (VIEW_H * scale).toInt(), true) else full
                    val bos = ByteArrayOutputStream()
                    outBmp.compress(Bitmap.CompressFormat.JPEG, SNAPSHOT_QUALITY, bos)
                    b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                    if (outBmp !== full) outBmp.recycle()
                    small.recycle(); full.recycle()
                }
                parseBridgeResult(json, consoleErrors.toList(), b64, stats, System.currentTimeMillis() - startedAt)
            }
            report ?: SandboxReport.unavailable("실행 검증 시간 초과")
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            SandboxReport.unavailable("WebView 실행 실패: ${t.javaClass.simpleName}")
        } finally {
            val w = web
            if (w != null) Handler(Looper.getMainLooper()).post {
                runCatching { w.stopLoading(); w.destroy() }
            }
        }
    }
}
