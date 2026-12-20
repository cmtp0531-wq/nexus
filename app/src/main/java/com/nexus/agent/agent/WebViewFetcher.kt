package com.nexus.agent.agent

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * 1.0.25 — JS 렌더링 페이지·403·빈 본문 폴백: 백그라운드 WebView 로 페이지를 렌더링한 뒤
 * `document.body.innerText` 를 evaluateJavascript 로 뽑아 온다. 타임아웃 기본 4초.
 * 결과 문자열 파싱은 [WebTools.decodeWebViewResult] 순수 파서로 분리해 단위 테스트한다.
 */
object WebViewFetcher {

    fun decodeResult(raw: String?): String = WebTools.decodeWebViewResult(raw)

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetch(context: Context, url: String, timeoutMs: Long = 4000L): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            var web: WebView? = null
            val done = AtomicBoolean(false)
            val handler = Handler(Looper.getMainLooper())
            var timeoutRunnable: Runnable? = null

            fun finish(result: String?) {
                if (!done.compareAndSet(false, true)) return
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                runCatching { web?.stopLoading() }
                runCatching { web?.destroy() }
                web = null
                if (cont.isActive) cont.resume(result?.takeIf { it.isNotBlank() })
            }

            runCatching {
                web = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = false
                    settings.blockNetworkImage = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, pageUrl: String?) {
                            val js = "(function(){try{return document.body?document.body.innerText:''}catch(e){return ''}})()"
                            view?.evaluateJavascript(js) { value -> finish(decodeResult(value)) }
                        }

                        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                            // 메인 프레임 오류면 기다리지 않고 종료
                            if (request == null || request.isForMainFrame) finish(null)
                        }
                    }
                    loadUrl(url)
                }
                timeoutRunnable = Runnable { finish(null) }
                handler.postDelayed(timeoutRunnable!!, timeoutMs)
            }.onFailure {
                finish(null)
            }
            cont.invokeOnCancellation {
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                runCatching { web?.stopLoading(); web?.destroy() }
                web = null
            }
        }
    }
}
