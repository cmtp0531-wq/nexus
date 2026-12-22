package com.nexus.agent.agent

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 1.0.52 — 완성된 HTML 을 사용자에게 주기 전에 **보이지 않는 WebView 에서 실제로 실행해** 자바스크립트 오류를 잡는다.
 * AI 검수만으로는 놓치는 문법 오류·없는 변수 같은 문제를 실제 엔진으로 확인하려는 것이다.
 * 파일·콘텐츠 접근은 막고, 어떤 이유로든 실행하지 못하면 빈 목록을 돌려줘 코딩 흐름을 방해하지 않는다.
 */
object ArtifactProbe {

    private const val RUN_MS = 1_800L
    private const val LIMIT_MS = 6_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(context: Context, html: String): List<String> = withContext(Dispatchers.Main) {
        val errors = LinkedHashSet<String>()
        var web: WebView? = null
        try {
            withTimeoutOrNull(LIMIT_MS) {
                var loaded = false
                web = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    // 화면에 붙이지 않으므로 크기를 직접 준다 (캔버스가 0×0 이 되지 않게)
                    measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                    layout(0, 0, 1280, 800)
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                            if (m != null && m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && isCodeError(m.message())) {
                                errors += "${m.message().take(240)} (${m.lineNumber()}번째 줄)"
                            }
                            return true
                        }
                        override fun onProgressChanged(view: WebView?, newProgress: Int) { if (newProgress >= 100) loaded = true }
                        // alert·confirm 이 뜨면 숨은 화면이 멈추므로 바로 닫는다
                        override fun onJsAlert(v: WebView?, u: String?, m: String?, r: android.webkit.JsResult?): Boolean { r?.confirm(); return true }
                        override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: android.webkit.JsResult?): Boolean { r?.cancel(); return true }
                        override fun onJsPrompt(v: WebView?, u: String?, m: String?, d: String?, r: android.webkit.JsPromptResult?): Boolean { r?.cancel(); return true }
                    }
                    loadDataWithBaseURL("https://nexus.local/", html, "text/html", "UTF-8", null)
                }
                while (!loaded) delay(60)
                delay(RUN_MS)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            // WebView 가 없거나 막힌 기기 — 실행 점검만 건너뛴다
        } finally {
            val w = web
            if (w != null) Handler(Looper.getMainLooper()).post { runCatching { w.stopLoading(); w.destroy() } }
        }
        errors.take(6)
    }

    /** 네트워크·권한처럼 코드 잘못이 아닌 콘솔 오류는 뺀다 */
    fun isCodeError(message: String): Boolean {
        val m = message.lowercase()
        val environment = listOf("failed to load resource", "net::", "cors", "permission", "not allowed by the user agent", "user gesture", "favicon", "webgl", "gpu", "audiocontext", "err_")
        if (environment.any { m.contains(it) }) return false
        return m.contains("error") || m.contains("uncaught") || m.contains("is not defined") || m.contains("unexpected")
    }
}
