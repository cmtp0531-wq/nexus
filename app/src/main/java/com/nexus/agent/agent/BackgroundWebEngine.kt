package com.nexus.agent.agent

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nexus.agent.ai.await
import com.nexus.agent.web.WebDomMap
import com.nexus.agent.web.WebNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * 1.0.37 — 숨겨진 백그라운드 웹 자동화 정책(순수 Kotlin).
 *
 *  - 사용자가 "내 화면에서 열어/눌러 줘" 처럼 직접 화면 조작을 시킬 때 → 기존 포그라운드 절차(open_url/open_app + 접근성).
 *  - "이거 수정해 놔 / 찾아 놔 / 확인해 놔 / 처리해 놔" 처럼 백그라운드 성격이거나
 *    웹 기반 서비스(독스·캔바·노션·지메일·깃허브·일반 웹사이트) 작업이고 화면에 띄우라는 말이 없을 때
 *    → 화면을 방해하지 않는 숨겨진 WebView([BackgroundWebEngine]) 로 처리한다.
 *  - 네이티브 안드로이드 앱 자체를 눌러야 하는 작업은 숨겨진 웹 엔진으로는 조작할 수 없으므로 open_app 으로 포그라운드에서 실행한다.
 *    (1.0.55 — "OS 보안상 백그라운드에서는 할 수 없다"는 거절 문구는 AI 가 실행을 포기하는 원인이 되어 제거했다.)
 */
object BackgroundWebPolicy {

    /** "해 놔" 같은 백그라운드 성격 표현 */
    val BACKGROUND_WORDS = listOf(
        "수정해 놔", "수정해놔", "찾아 놔", "찾아놔", "확인해 놔", "확인해놔", "처리해 놔", "처리해놔",
        "정리해 놔", "정리해놔", "해 놔", "해놔", "돌려 놔", "돌려놔", "넣어 놔", "넣어놔", "올려 놔", "올려놔",
        "백그라운드", "뒤에서", "따로 띄워", "따로 띄우", "따로 실행", "따로 돌려", "숨겨서", "숨기고", "몰래 처리",
        "화면에 안 띄", "화면 안 띄", "화면에 띄우지", "안 띄우고", "조용히 처리", "알아서 처리", "알아서 해",
        "해 둬", "해둬",
    )

    /** 화면에 직접 띄워 달라는 표현 */
    val FOREGROUND_WORDS = listOf(
        "내 화면에서", "화면에서 열어", "화면에 띄워", "화면에 열어", "지금 화면", "눌러 줘", "눌러줘",
        "열어서 눌러", "직접 열어", "보여 줘", "보여줘",
    )

    /** 열기·조작을 직접 요구하는 동사 (웹 서비스 이름이 있어도 포그라운드로) */
    val FOREGROUND_VERBS = listOf(
        "열어", "열기", "들어가", "접속", "띄워", "띄우", "실행해", "실행시켜", "켜줘", "켜 줘", "틀어", "재생해",
        "open ", "launch ", "navigate",
    )

    /** 웹 기반 서비스·사이트 작업 표현 */
    val WEB_SERVICE_WORDS = listOf(
        "독스", "구글 문서", "google docs", "docs.google", "캔바", "canva", "노션", "notion",
        "지메일", "gmail", "깃허브", "github", "드라이브", "drive", "구글 시트", "스프레드시트", "슬라이드",
        "웹사이트", "홈페이지", "사이트", "페이지", "블로그", "http://", "https://", "www.", ".com", ".kr", ".org", ".net",
    )

    /** 네이티브 앱 조작이 꼭 필요한 표현 (숨겨진 웹으로 불가 → open_app 포그라운드) */
    val NATIVE_APP_WORDS = listOf(
        "네이티브 앱", "설치된 앱", "앱에서 눌러", "앱을 눌러", "카톡 앱", "설정 앱", "홈 화면",
    )

    fun isBackgroundRequest(goal: String): Boolean {
        val t = goal.lowercase()
        return BACKGROUND_WORDS.any { t.contains(it.lowercase()) }
    }

    fun isWebServiceWork(goal: String): Boolean {
        val t = goal.lowercase()
        return WEB_SERVICE_WORDS.any { t.contains(it.lowercase()) }
    }

    fun isExplicitForeground(goal: String): Boolean {
        val t = goal.lowercase()
        return FOREGROUND_WORDS.any { t.contains(it.lowercase()) }
    }

    fun hasForegroundVerb(goal: String): Boolean {
        val t = goal.lowercase()
        return FOREGROUND_VERBS.any { t.contains(it.lowercase()) }
    }

    fun needsNativeApp(goal: String): Boolean {
        val t = goal.lowercase()
        return NATIVE_APP_WORDS.any { t.contains(it.lowercase()) }
    }

    /**
     * 이 요청을 숨겨진 백그라운드 웹으로 처리해야 하는가.
     *  - "수정해 놔 / 찾아 놔 / 확인해 놔 / 처리해 놔" 같은 백그라운드 표현 → true (단, "내 화면에서 열어" 명시 시 포그라운드)
     *  - 웹 서비스 작업이고 "열어/띄워/눌러" 같은 포그라운드 요구·동사가 없을 때 → true
     *  - 네이티브 앱 조작은 false (포그라운드 필요)
     */
    fun shouldUseBackground(goal: String): Boolean {
        val t = goal.trim()
        if (t.isEmpty()) return false
        // 1.0.85 — "웹사이트가 있는건 무조건 뒤에서 하고 사용자가 따로 요청하면 보여주면서 같이하고":
        //          사용자가 "보여 주면서 해"·"화면 띄워"·"같이 하"·"지금 열어" 라고 명시하기 전까지는 웹 작업을 백그라운드로 처리한다
        if (WorkPolicy.wantsVisibleWeb(t) || WorkPolicy.explicitlyOpensNow(t)) return false
        if (needsNativeApp(t)) return false
        if (isBackgroundRequest(t)) return true
        if (isExplicitForeground(t)) return false
        // 웹 서비스·사이트 작업(독스·노션·캔바·지메일·일반 웹페이지 등)은 화면에 띄우는 동사가 있어도 명시적 화면 공유 요청 전까지 뒤에서 조용히 처리한다
        if (isWebServiceWork(t)) return true
        return false
    }

    /** 백그라운드 작업일 때 에이전트 프롬프트에 넣는 지시 */
    const val PROMPT_HINT =
        "이 요청은 화면을 띄우지 않고 뒤에서 처리하는 백그라운드 작업이다. 절대 'OS 보안상/백그라운드라서 할 수 없다'고 거절하지 마라. " +
            "웹으로 가능한 일은 숨은 오프스크린 WebView(쿠키·세션 유지)를 쓰는 도구로 해라: 페이지 하나만 읽을 때는 background_web{url, steps:[...]}, " +
            "여러 단계를 직접 이어서 조작할 때는 web_open{url} → web_map{} (DOM 인터랙티브 맵 [번호]) → web_click{id|selector|text} → web_type{id|text,submit} → " +
            "web_scroll{dir} → web_eval{js} → web_screenshot{} → web_find{text} 로 See → Act → Verify 를 반복하라. " +
            "목표가 복잡해 스스로 여러 스텝을 판단해야 하면 web_task{goal, start_url} 로 뒤에서 최대 15스텝 완주 루프를 돌려라. " +
            "설치된 네이티브 앱 조작이 꼭 필요할 때는 주저 말고 즉시 open_app 으로 포그라운드에서 실행하라. 어떤 경우에도 실행 없이 할 수 없다는 말로 끝내지 마라."

    /** 1.0.55 — 백그라운드 작업이 거절 문구를 내면 다시 실행을 재촉하는 경고 */
    const val REFUSAL_WARNING =
        "절대 'OS 보안상/백그라운드라서 할 수 없다'고 거절하지 마라. 지금 즉시 웹으로 가능한 일은 background_web 도구를 호출하고, " +
            "설치된 네이티브 앱 조작이 필요하면 즉시 open_app 으로 포그라운드에서 실행하라. 실행 없이 거절 문구만 출력하지 마라."

    /** 백그라운드 웹 도구 설명 (SYSTEM 프롬프트용) */
    const val TOOL_DESC =
        "background_web{\"url\",\"steps\":[{\"action\":\"read|click|type|wait|goto|scroll\",\"selector\",\"text\",\"submit\",\"ms\",\"url\"}],\"max_chars\"} · " +
            "web_task{\"goal\",\"start_url\",\"max_steps\"}(뒤에서 최대 15스텝 See→Act→Verify 완주) · web_open{\"url\"} · web_map{} · web_click{\"id\"|\"selector\"|\"text\"} · " +
            "web_type{\"id\",\"text\",\"submit\"} · web_scroll{\"dir\"} · web_eval{\"js\"} · web_screenshot{} · web_find{\"text\"} · web_read{\"max_chars\"}" +
            "(사용자 화면에 띄우지 않는 숨겨진 WebView 로 쿠키·세션을 유지한 채 페이지 로드·DOM 인터랙티브 맵·클릭·입력·스크롤·JS·스크린샷 후 결과만 보고)"
}

/** 백그라운드 웹 요청의 단계 하나 */
data class BgStep(
    val action: String,
    val selector: String = "",
    val text: String = "",
    val submit: Boolean = false,
    val ms: Long = 800L,
    val url: String = "",
)

/** 백그라운드 웹 요청 전체 */
data class BgRequest(
    val url: String,
    val steps: List<BgStep> = emptyList(),
    val maxChars: Int = 5000,
)

/**
 * 1.0.37 — 숨겨진 백그라운드 웹 자동화 엔진.
 *
 *  - 화면에 붙이지 않은(어떤 Window 에도 addView 하지 않은) WebView 를 하나 만들되,
 *    1.0.55 부터는 가상 화면 1080×1920 으로 실제 measure/layout 하고 visibility INVISIBLE 로 레이아웃을 유지한다
 *    (GONE·0×0 이면 offsetParent === null 로 잡혀 React/SPA 클릭·입력·innerText 가 실패했다).
 *    쿠키·세션(CookieManager)을 유지한 채 페이지를 불러오고 DOM 을 읽고 클릭·입력한다.
 *  - 사용자의 화면에는 아무것도 뜨지 않고, 최종 텍스트 결과만 반환한다.
 *  - [remoteUrl] (Settings.remoteBrowserUrl) 이 설정돼 있으면 원격 헤드리스 서버(POST {url}/run)로 먼저 넘기고,
 *    실패하면 로컬 숨겨진 WebView 로 폴백한다.
 */
class BackgroundWebEngine(
    private val context: Context,
    private val http: OkHttpClient,
    private val remoteUrl: () -> String = { "" },
) {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private val lastText = AtomicReference("")

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebOnMain(): WebView {
        web?.let { return it }
        val w = WebView(context)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            // 1.0.55 — 팝업·새 창으로 빠지지 않게 하고, 모바일·데스크톱 공통 UA 로 레이아웃이 갈리지 않게 한다
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgentString + " NOXBackground/1.55"
        }
        // 1.0.55 — 절대 화면에 붙이지 않되 GONE(0×0 레이아웃 소멸) 대신 INVISIBLE 로 가상 화면 크기를 유지한다.
        //   offsetParent === null / getBoundingClientRect 0×0 이면 React·SPA 의 click·type·innerText 가 전부 NOT_FOUND 가 된다.
        w.visibility = View.INVISIBLE
        // 1.0.86 — 화면에 붙지 않은 WebView 도 소프트웨어 Canvas 로 그려 오프스크린 스크린샷(web_screenshot)을 만들 수 있게 한다
        runCatching { w.setLayerType(View.LAYER_TYPE_SOFTWARE, null) }
        applyVirtualViewport(w)
        runCatching {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(w, true)
            }
        }
        w.webViewClient = WebViewClient()
        web = w
        return w
    }

    /** 1.0.55 — 화면 없이도 레이아웃·뷰포트가 실제 크기가 되도록 가상 화면(1080×1920)을 measure/layout 한다 */
    private fun applyVirtualViewport(w: WebView) {
        runCatching {
            w.measure(
                View.MeasureSpec.makeMeasureSpec(VIRTUAL_WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(VIRTUAL_HEIGHT, View.MeasureSpec.EXACTLY),
            )
            w.layout(0, 0, VIRTUAL_WIDTH, VIRTUAL_HEIGHT)
        }
    }

    /** URL 을 숨겨진 WebView 에서 연다. 페이지 로드 완료 + SPA DOM 안정까지 기다린다. */
    suspend fun open(url: String, timeoutMs: Long = 20_000L): Boolean = withContext(Dispatchers.Main) {
        val target = url.trim()
        if (target.isEmpty()) return@withContext false
        val w = ensureWebOnMain()
        applyVirtualViewport(w)
        val done = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                w.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                        // 1.0.55 — 메인 프레임 리다이렉트·로그인 이동은 WebView 가 그대로 따라가게 둔다
                        return false
                    }
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        // about:blank 초기 콜백·리다이렉트 전 빈 문서는 무시하고 실제 문서 완료만 받는다
                        if (!loadedUrl.isNullOrBlank() && loadedUrl.startsWith("about:blank") && !target.startsWith("about:blank")) return
                        if (cont.isActive) cont.resume(true)
                    }
                    override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                        // 메인 문서 실패만 알린다
                        if (request?.isForMainFrame == true && cont.isActive) cont.resume(false)
                    }
                }
                cont.invokeOnCancellation { runCatching { w.stopLoading() } }
                w.loadUrl(target)
            }
        } ?: false
        if (!done) return@withContext false
        runCatching { CookieManager.getInstance().flush() }
        // 1.0.55 — onPageFinished 직후에도 React·Vue 가 비동기 데이터를 그리므로 DOM 이 짧게 안정될 때까지 기다린다
        awaitDomSettled(w)
        true
    }

    /** 1.0.55 — SPA 초기 렌더 안정 대기: readyState=complete 이고 DOM 요소·텍스트 수가 두 번 연속 같으면 끝낸다 */
    private suspend fun awaitDomSettled(w: WebView, maxWaitMs: Long = DOM_SETTLE_MS) {
        val js = "(function(){var b=document.body;if(!b)return document.readyState+':0:0';" +
            "var all=b.getElementsByTagName('*').length;var txt=(b.innerText||'').length;" +
            "return document.readyState+':'+all+':'+txt;})()"
        val deadline = System.currentTimeMillis() + maxWaitMs
        var prev = ""
        var stable = 0
        while (System.currentTimeMillis() < deadline) {
            delay(120L)
            val sig = runCatching { evalJs(w, js) }.getOrDefault("")
            if (sig.startsWith("complete") && sig == prev) {
                stable++
                if (stable >= 2) return
            } else {
                stable = 0
            }
            prev = sig
        }
        delay(150L)
    }

    /** 현재 페이지의 DOM 본문 텍스트를 읽는다. (결과만 반환 — 화면 표시 없음) */
    suspend fun readText(maxChars: Int = 5000): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext ""
        val titleJs = "document.title || ''"
        val bodyJs = "(document.body ? (document.body.innerText || document.body.textContent || '') : '')"
        val title = evalJs(w, titleJs).trim()
        val body = evalJs(w, bodyJs).replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
        val out = if (title.isBlank()) body else "제목: $title\n$body"
        lastText.set(out)
        out.take(maxChars.coerceIn(200, 20_000))
    }

    private suspend fun evalJs(w: WebView, js: String): String = suspendCancellableCoroutine { cont ->
        runCatching {
            w.evaluateJavascript(js) { raw ->
                if (!cont.isActive) return@evaluateJavascript
                val value = runCatching {
                    if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") ""
                    else JSONTokener(raw).nextValue()?.toString() ?: raw
                }.getOrElse { raw.orEmpty() }
                cont.resume(value)
            }
        }.onFailure { if (cont.isActive) cont.resume("") }
    }

    // ─────────── 1.0.86 — 풀 스텝 웹 자동화: DOM 인터랙티브 맵 · 웹 액션 · 오프스크린 스크린샷 ───────────

    /** 현재 페이지 URL */
    suspend fun currentUrl(): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext ""
        evalJs(w, "location.href || ''").trim()
    }

    /** 현재 페이지 제목 */
    suspend fun currentTitle(): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext ""
        evalJs(w, "document.title || ''").trim()
    }

    /**
     * 1.0.86 — DOM 인터랙티브 맵: 화면에 보이는 링크·버튼·입력창·선택창·contenteditable 에 번호를 매겨 돌려준다.
     *  각 요소에 data-nox-ai="nox{번호}" 를 붙이므로 [clickTarget]/[typeTarget] 이 번호로 바로 찾는다.
     */
    suspend fun domMap(): List<WebNode> = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext emptyList()
        val raw = evalJs(w, mapJs())
        WebDomMap.parse(raw)
    }

    /** 번호(id) 또는 CSS 셀렉터 또는 글자(text)로 클릭 */
    suspend fun clickTarget(id: Int? = null, selector: String = "", text: String = ""): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "실패: 페이지가 열려 있지 않음"
        val res = if (id != null) evalJs(w, clickByIdJs(id)) else evalJs(w, clickJs(selector, text))
        delay(500L)
        res
    }

    /** 번호(id) 또는 셀렉터/라벨로 입력창 찾아 입력 */
    suspend fun typeTarget(id: Int? = null, selector: String = "", text: String = "", submit: Boolean = false): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "실패: 페이지가 열려 있지 않음"
        val res = if (id != null) evalJs(w, typeByIdJs(id, text, submit)) else evalJs(w, typeJs(selector, text, submit))
        delay(450L)
        res
    }

    /** 방향 스크롤 (up/down/top/bottom/left/right) — 뷰포트 80% 씩 */
    suspend fun scrollDir(dir: String = "down"): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "실패: 페이지가 열려 있지 않음"
        val js = when (dir.trim().lowercase()) {
            "up" -> "(function(){var y=Math.max(400,window.innerHeight*0.8);window.scrollBy(0,-y);return 'SCROLL:up';})()"
            "top" -> "(function(){window.scrollTo(0,0);return 'SCROLL:top';})()"
            "bottom" -> "(function(){window.scrollTo(0,document.body?document.body.scrollHeight:99999);return 'SCROLL:bottom';})()"
            "left" -> "(function(){window.scrollBy(-Math.max(400,window.innerWidth*0.8),0);return 'SCROLL:left';})()"
            "right" -> "(function(){window.scrollBy(Math.max(400,window.innerWidth*0.8),0);return 'SCROLL:right';})()"
            else -> "(function(){var y=Math.max(400,window.innerHeight*0.8);window.scrollBy(0,y);return 'SCROLL:down';})()"
        }
        val res = evalJs(w, js)
        delay(350L)
        res
    }

    /** 임의 JS 실행 (숨은 WebView 안에서만) — 결과를 문자열로 돌려준다 */
    suspend fun evalPublic(js: String): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "실패: 페이지가 열려 있지 않음"
        evalJs(w, "(function(){\n" + js + "\n})()")
    }

    /**
     * 1.0.86 — 오프스크린 Canvas 스크린샷(JPEG Base64) → Vision 모델에 전달.
     *  숨은 WebView 를 소프트웨어 레이어로 그려 비트맵에 담고 최대 변 [maxDim] 으로 줄여 JPEG 로 압축한다.
     */
    suspend fun screenshotJpegB64(maxDim: Int = SCREENSHOT_MAX_DIM, quality: Int = SCREENSHOT_QUALITY): String? = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext null
        return@withContext runCatching {
            applyVirtualViewport(w)
            val sw = w.width.coerceAtLeast(VIRTUAL_WIDTH)
            val sh = w.height.coerceAtLeast(VIRTUAL_HEIGHT)
            val scale = (maxDim.toFloat() / maxOf(sw, sh)).coerceAtMost(1f)
            val bw = (sw * scale).toInt().coerceAtLeast(1)
            val bh = (sh * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(android.graphics.Color.WHITE)
            canvas.scale(bw.toFloat() / sw, bh.toFloat() / sh)
            w.draw(canvas)
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 90), out)
            bmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    /** 페이지에서 글자가 들어간 요소만 간단히 찾아 목록으로 (web_find) */
    suspend fun findTextNodes(query: String): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "실패: 페이지가 열려 있지 않음"
        evalJs(w, "(function(){var q=" + jsQuote(query) + ";var out=[];var all=document.querySelectorAll('a,button,span,div,p,li,h1,h2,h3,h4,td,label');" +
            "for(var i=0;i<all.length&&out.length<20;i++){var e=all[i];var t=((e.innerText||'')+'').trim();if(!t||t.length>140)continue;if(t.toLowerCase().indexOf(q.toLowerCase())<0)continue;" +
            "var r=e.getBoundingClientRect();if(r.width<=0||r.height<=0)continue;" +
            "var inter=e.closest('a,button,[role=button]');" +
            "if(inter){var fid=900+out.length;if(!inter.getAttribute('data-nox-ai'))inter.setAttribute('data-nox-ai','nox'+fid);out.push('['+fid+'] '+inter.tagName.toLowerCase()+' \"'+t.slice(0,80)+'\" → '+(inter.href||''));}" +
            "else out.push('· '+t.slice(0,100));}return out.length?out.slice(0,20).join('\\n'):'FOUND_NONE';})()")
    }

    suspend fun click(selector: String = "", text: String = ""): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "페이지가 열리지 않음"
        val res = evalJs(w, clickJs(selector, text))
        delay(500L)
        res
    }

    suspend fun type(selector: String, text: String, submit: Boolean = false): String = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext "페이지가 열리지 않음"
        val res = evalJs(w, typeJs(selector, text, submit))
        delay(450L)
        res
    }

    /**
     * 요청 전체 실행: (원격 서버가 설정돼 있으면 먼저 시도) → 숨겨진 WebView 로 로드·단계 실행 → 결과 텍스트만 반환.
     * 반환 문자열은 실행 로그 + 페이지 본문이다. (호출부가 금고 비밀번호를 `••••` 로 정화해 기록)
     */
    suspend fun run(req: BgRequest): String {
        val base = remoteUrl().trim()
        if (base.isNotBlank()) {
            val remote = runCatching { runRemote(base, req) }.getOrNull()
            if (!remote.isNullOrBlank()) return remote
        }
        val url = req.url.trim()
        if (url.isEmpty()) return "실패: 열 주소(url)가 비어 있어요."
        val log = mutableListOf<String>()
        val ok = open(url)
        if (!ok) return "실패: 페이지를 불러오지 못했어요 ($url)"
        log += "열기 완료: $url"
        var resultText = ""
        val steps = req.steps.take(12)
        for (step in steps) {
            when (step.action.lowercase()) {
                "read", "text", "extract" -> {
                    resultText = readText(req.maxChars)
                    log += "읽기: ${resultText.length}자"
                }
                "click" -> log += "클릭: " + click(step.selector, step.text).take(120)
                "type", "fill", "input" -> log += "입력: " + type(step.selector, step.text, step.submit).take(120)
                "wait" -> { delay(step.ms.coerceIn(100L, 8000L)); log += "대기 ${step.ms}ms" }
                "goto" -> {
                    val u = step.url.ifBlank { step.text }
                    log += "이동 ${if (open(u)) "완료" else "실패"}: $u"
                }
                "scroll" -> {
                    withContext(Dispatchers.Main) {
                        web?.let { w -> runCatching { w.evaluateJavascript("window.scrollBy(0, Math.max(400, window.innerHeight * 0.8));", null) } }
                    }
                    delay(350L)
                    log += "스크롤"
                }
                else -> log += "알 수 없는 단계: ${step.action}"
            }
        }
        if (resultText.isBlank()) resultText = readText(req.maxChars)
        return (log.joinToString("\n") + "\n\n[페이지 내용]\n" + resultText).trim()
    }

    /** 원격 헤드리스 서버로 요청을 넘긴다 (POST {base}/run, JSON). */
    private suspend fun runRemote(base: String, req: BgRequest): String {
        val steps = JSONArray()
        req.steps.forEach { s ->
            steps.put(
                JSONObject()
                    .put("action", s.action)
                    .put("selector", s.selector)
                    .put("text", s.text)
                    .put("submit", s.submit)
                    .put("ms", s.ms)
                    .put("url", s.url),
            )
        }
        val body = JSONObject().put("url", req.url).put("steps", steps).put("maxChars", req.maxChars).toString()
        val httpUrl = base.trimEnd('/') + "/run"
        val r = Request.Builder()
            .url(httpUrl)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(r).await().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("원격 브라우저 HTTP ${resp.code}")
            runCatching {
                val o = JSONObject(text)
                val report = o.optString("report").ifBlank { o.optString("result") }.ifBlank { o.optString("text") }
                if (report.isNotBlank()) report else o.optString("output")
            }.getOrNull().orEmpty()
        }
    }

    fun close() {
        main.post {
            runCatching { web?.stopLoading() }
            runCatching { web?.destroy() }
            web = null
        }
    }

    companion object {
        /** 1.0.55 — 화면에 붙지 않은 숨겨진 WebView 의 가상 뷰포트 크기 */
        const val VIRTUAL_WIDTH = 1080
        const val VIRTUAL_HEIGHT = 1920
        /** 1.0.55 — SPA 초기 렌더 DOM 안정 대기 최대 시간 */
        const val DOM_SETTLE_MS = 2_500L
        /** 1.0.86 — 오프스크린 스크린샷 최대 변·JPEG 품질 */
        const val SCREENSHOT_MAX_DIM = 720
        const val SCREENSHOT_QUALITY = 60
        /** 1.0.86 — DOM 인터랙티브 맵에서 요소에 붙이는 속성 이름 */
        const val NODE_ATTR = "data-nox-ai"

        /**
         * 1.0.86 — DOM 인터랙티브 맵 JS: 보이는 링크·버튼·입력창·선택창·contenteditable 을 훑어
         * 번호(id)·역할·라벨·placeholder·value·href·중심좌표를 JSON 배열로 돌려주고, 요소에는 data-nox-ai="nox{id}" 를 붙인다.
         */
        fun mapJs(): String =
            "(function(){var sel='a[href],button,input:not([type=hidden]),textarea,select,[role=button],[role=link],[role=tab],[role=menuitem],[contenteditable=true],[onclick],summary';" +
                "var all=document.querySelectorAll(sel);var out=[];var n=0;" +
                "function vis(e){try{var r=e.getBoundingClientRect();var s=getComputedStyle(e);return r.width>0&&r.height>0&&s.display!=='none'&&s.visibility!=='hidden'&&s.opacity!=='0';}catch(x){return false;}}" +
                "for(var i=0;i<all.length&&out.length<60;i++){var e=all[i];if(!vis(e))continue;" +
                "var r=e.getBoundingClientRect();var tag=e.tagName.toLowerCase();var type=(e.getAttribute('type')||'').toLowerCase();" +
                "var role=tag==='a'?'링크':(tag==='button'||type==='button'||type==='submit')?'버튼':(tag==='input'&&(type==='checkbox'||type==='radio'))?'선택':(tag==='input'||tag==='textarea'||e.isContentEditable)?'입력창':tag==='select'?'드롭다운':'요소';" +
                "var lab=((e.innerText||e.value||e.getAttribute('aria-label')||e.getAttribute('placeholder')||e.getAttribute('title')||'')+'').trim().replace(/\\s+/g,' ').slice(0,80);" +
                "e.setAttribute('data-nox-ai','nox'+n);" +
                "out.push({id:n,role:role,tag:tag,text:lab,value:(e.value||'').toString().slice(0,60),placeholder:(e.getAttribute('placeholder')||'').slice(0,60),href:(e.href||e.getAttribute('href')||'').toString().slice(0,140),x:Math.round(r.left+r.width/2),y:Math.round(r.top+r.height/2)});n++;}" +
                "return JSON.stringify(out);})()"

        /** 1.0.86 — data-nox-ai 노드(id)를 찾아 PointerEvent+MouseEvent+click() 로 누르는 JS (React·SPA 호환) */
        fun clickByIdJs(id: Int): String =
            "(function(){var el=document.querySelector('[data-nox-ai=nox$id]');" +
                "if(!el)return 'NOT_FOUND';try{el.scrollIntoView({block:'center',inline:'center'});}catch(e){}try{if(el.focus)el.focus();}catch(e){}" +
                "var r=el.getBoundingClientRect();var o={bubbles:true,cancelable:true,view:window,clientX:r.left+r.width/2,clientY:r.top+r.height/2,button:0};" +
                "try{if(typeof PointerEvent!=='undefined')el.dispatchEvent(new PointerEvent('pointerdown',o));}catch(e){}" +
                "try{el.dispatchEvent(new MouseEvent('mousedown',o));}catch(e){}" +
                "try{if(typeof PointerEvent!=='undefined')el.dispatchEvent(new PointerEvent('pointerup',o));}catch(e){}" +
                "try{el.dispatchEvent(new MouseEvent('mouseup',o));}catch(e){}" +
                "try{if(typeof el.click==='function'){el.click();}else{el.dispatchEvent(new MouseEvent('click',o));}}catch(e){return 'CLICK_ERROR:'+e;}" +
                "return 'CLICKED:'+((el.innerText||el.value||el.tagName||'').slice(0,40).trim());})()"

        /** 1.0.86 — data-nox-ai 노드(id) 입력창에 값을 넣고 input·change(+submit) 이벤트를 쏘는 JS */
        fun typeByIdJs(id: Int, text: String, submit: Boolean): String =
            "(function(){var el=document.querySelector('[data-nox-ai=nox$id]');var v=" + jsQuote(text) + ";" +
                "if(!el)return 'NOT_FOUND';try{el.focus();}catch(e){}" +
                "if(el.isContentEditable){try{el.textContent=v;}catch(e){el.innerText=v;}}" +
                "else{var proto=el.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:el.tagName==='SELECT'?window.HTMLSelectElement.prototype:window.HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(proto,'value');if(d&&d.set){d.set.call(el,v);}else{el.value=v;}}" +
                "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:v}));}catch(e){el.dispatchEvent(new Event('input',{bubbles:true}));}" +
                "el.dispatchEvent(new Event('change',{bubbles:true}));" +
                (if (submit) "el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));" +
                    "el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));" +
                    "try{if(el.form){var sb=el.form.querySelector('button[type=submit],input[type=submit]');if(sb){sb.click();}else{el.form.submit();}}}catch(e){}" else "") +
                "return 'TYPED:'+(el.tagName||'EL')+':'+v.length;})()"

        /** JS 문자열 리터럴로 안전하게 감싼다 */
        fun jsQuote(s: String): String = JSONObject.quote(s)

        /**
         * 1.0.55 — 셀렉터가 있으면 그 요소, 없으면 글자(text)가 일치/포함되는 클릭 가능한 요소를 찾아 클릭하는 JS.
         *  - getBoundingClientRect 기준으로 보이는(visible) 요소만 우선 찾는다 (offsetParent === null 인 숨은 요소 무시).
         *  - 정확히 같은 글자 → 포함하는 글자 순, a/button/[role=button] 같은 상호작용 요소를 먼저 찾는다.
         *  - React·SPA 호환: PointerEvent/MouseEvent(down/up) 후 click() 을 쏜다.
         */
        fun clickJs(selector: String, text: String): String =
            "(function(){var el=null;var sel=${jsQuote(selector)};var t=${jsQuote(text)}.trim();" +
                "function vis(e){if(!e)return false;try{var r=e.getBoundingClientRect();var s=window.getComputedStyle(e);" +
                "return r.width>0&&r.height>0&&s.display!=='none'&&s.visibility!=='hidden'&&s.pointerEvents!=='none';}catch(x){return false;}}" +
                "function label(e){return ((e.innerText||e.value||e.getAttribute('aria-label')||e.getAttribute('title')||'')+'').trim();}" +
                "function findByText(list,word,exact){for(var i=0;i<list.length;i++){var e=list[i];if(!vis(e))continue;" +
                "var s=label(e);if(!s)continue;if(exact?(s===word||(s.indexOf(word)>=0&&s.length<=word.length+4)):s.indexOf(word)>=0)return e;}return null;}" +
                "if(sel){try{var cand=document.querySelectorAll(sel);for(var i=0;i<cand.length;i++){if(vis(cand[i])){el=cand[i];break;}}if(!el&&cand.length>0)el=cand[0];}catch(e){}}" +
                "var inter=document.querySelectorAll('a,button,input[type=button],input[type=submit],[role=button],[role=link],[role=tab],[role=menuitem],label,summary');" +
                "if(!el&&t!==''){el=findByText(inter,t,true)||findByText(inter,t,false);}" +
                "if(!el&&t!==''){var all=document.querySelectorAll('span,div,p,li,td,h1,h2,h3,h4,strong,b');el=findByText(all,t,true)||findByText(all,t,false);}" +
                "if(!el&&t===''){for(var j=0;j<inter.length;j++){if(vis(inter[j])){el=inter[j];break;}}}" +
                "if(!el)return 'NOT_FOUND';" +
                "try{el.scrollIntoView({block:'center',inline:'center'});}catch(e){}" +
                "try{if(el.focus)el.focus();}catch(e){}" +
                "var r=el.getBoundingClientRect();var o={bubbles:true,cancelable:true,view:window,clientX:r.left+r.width/2,clientY:r.top+r.height/2,button:0};" +
                "try{if(typeof PointerEvent!=='undefined')el.dispatchEvent(new PointerEvent('pointerdown',o));}catch(e){}" +
                "try{el.dispatchEvent(new MouseEvent('mousedown',o));}catch(e){}" +
                "try{if(typeof PointerEvent!=='undefined')el.dispatchEvent(new PointerEvent('pointerup',o));}catch(e){}" +
                "try{el.dispatchEvent(new MouseEvent('mouseup',o));}catch(e){}" +
                "try{if(typeof el.click==='function'){el.click();}else{el.dispatchEvent(new MouseEvent('click',o));}}catch(e){return 'CLICK_ERROR:'+e;}" +
                "return 'CLICKED:'+((el.innerText||el.value||el.tagName||'').slice(0,40).trim());})()"

        /**
         * 1.0.55 — 셀렉터(또는 placeholder/aria-label/글자)에 해당하는 보이는 입력란에 값을 넣고 input·change 이벤트를 쏘는 JS.
         * [text] 값은 반환하지 않는다.
         */
        fun typeJs(selector: String, text: String, submit: Boolean): String =
            "(function(){var el=null;var sel=${jsQuote(selector)};var v=${jsQuote(text)};" +
                "function vis(e){if(!e)return false;try{var r=e.getBoundingClientRect();var s=window.getComputedStyle(e);" +
                "return r.width>0&&r.height>0&&s.display!=='none'&&s.visibility!=='hidden';}catch(x){return false;}}" +
                "if(sel){try{var cand=document.querySelectorAll(sel);for(var i=0;i<cand.length;i++){if(vis(cand[i])){el=cand[i];break;}}if(!el&&cand.length>0)el=cand[0];}catch(e){}}" +
                "if(!el){var all=document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=true],[role=textbox]');" +
                "var lab=sel.toLowerCase();var byLab=null;var firstVis=null;" +
                "for(var i=0;i<all.length;i++){var e=all[i];if(!vis(e))continue;if(!firstVis)firstVis=e;" +
                "var s=((e.placeholder||e.getAttribute('aria-label')||e.name||e.id||'')+'').toLowerCase();" +
                "if(lab&&s.indexOf(lab)>=0){byLab=e;break;}}" +
                "el=byLab||firstVis;" +
                "if(!el){for(var k=0;k<all.length;k++){if(all[k].tagName!=='SELECT'){el=all[k];break;}}}}" +
                "if(!el)return 'NOT_FOUND';try{el.focus();}catch(e){}" +
                "if(el.isContentEditable){try{el.textContent=v;}catch(e){el.innerText=v;}}" +
                "else{" +
                "var proto=el.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(proto,'value');if(d&&d.set){d.set.call(el,v);}else{el.value=v;}}" +
                "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:v}));}catch(e){el.dispatchEvent(new Event('input',{bubbles:true}));}" +
                "el.dispatchEvent(new Event('change',{bubbles:true}));" +
                (if (submit) "el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));" +
                    "el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));" +
                    "try{if(el.form){var sb=el.form.querySelector('button[type=submit],input[type=submit]');if(sb){sb.click();}else{el.form.submit();}}}catch(e){}" else "") +
                "return 'TYPED:'+(el.tagName||'EL')+':'+v.length;})()"

        /** background_web 도구 args(JSONObject) → [BgRequest]. 순수 함수(단위 테스트 대상). */
        fun parseRequest(urlArg: String, stepsArr: JSONArray?): BgRequest {
            val steps = mutableListOf<BgStep>()
            if (stepsArr != null) {
                for (i in 0 until minOf(stepsArr.length(), 12)) {
                    val o = stepsArr.optJSONObject(i) ?: continue
                    val act = o.optString("action").ifBlank { o.optString("type") }.trim().lowercase()
                    if (act.isEmpty()) continue
                    steps += BgStep(
                        action = act,
                        selector = o.optString("selector", o.optString("css", "")),
                        text = o.optString("text", o.optString("value", "")),
                        submit = o.optBoolean("submit", false),
                        ms = o.optString("ms").toLongOrNull() ?: o.optLong("ms", 800L),
                        url = o.optString("url", ""),
                    )
                }
            }
            return BgRequest(url = urlArg.trim(), steps = steps)
        }
    }
}
