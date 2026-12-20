package com.nexus.agent.agent

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nexus.agent.ai.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
 *  - 네이티브 안드로이드 앱 자체를 눌러야 하는 작업은 OS 보안상 백그라운드 조작이 불가하므로 포그라운드로.
 */
object BackgroundWebPolicy {

    /** "해 놔" 같은 백그라운드 성격 표현 */
    val BACKGROUND_WORDS = listOf(
        "수정해 놔", "수정해놔", "찾아 놔", "찾아놔", "확인해 놔", "확인해놔", "처리해 놔", "처리해놔",
        "정리해 놔", "정리해놔", "해 놔", "해놔", "돌려 놔", "돌려놔", "넣어 놔", "넣어놔", "올려 놔", "올려놔",
        "백그라운드", "화면에 안 띄", "화면 안 띄", "화면에 띄우지", "조용히 처리", "알아서 처리", "알아서 해",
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

    /** 네이티브 앱 조작이 꼭 필요한 표현 (OS 보안상 백그라운드 불가 → 포그라운드) */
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
        if (needsNativeApp(t)) return false
        if (isBackgroundRequest(t) && !isExplicitForeground(t)) return true
        if (isWebServiceWork(t) && !isExplicitForeground(t) && !hasForegroundVerb(t)) return true
        return false
    }

    /** 백그라운드 작업일 때 에이전트 프롬프트에 넣는 지시 */
    const val PROMPT_HINT =
        "이 요청은 화면을 띄우지 않고 처리하는 백그라운드 작업이다. 사용자 화면을 방해하지 않도록 open_url/open_app 대신 " +
            "숨겨진 웹 엔진 도구 background_web{url, steps:[{action:'read'|'click'|'type'|'wait'|'goto', selector, text, submit, ms}]} 을 써서 " +
            "페이지를 불러오고 읽고 클릭·입력·편집한 뒤 결과만 보고하라. 단, 네이티브 안드로이드 앱 자체를 눌러야만 하는 작업은 " +
            "OS 보안상 백그라운드 조작이 불가하므로 그때만 open_app 으로 포그라운드 전환하라."

    /** 백그라운드 웹 도구 설명 (SYSTEM 프롬프트용) */
    const val TOOL_DESC =
        "background_web{\"url\",\"steps\":[{\"action\":\"read|click|type|wait|goto|scroll\",\"selector\",\"text\",\"submit\",\"ms\",\"url\"}],\"max_chars\"}" +
            "(사용자 화면에 띄우지 않는 숨겨진 WebView 로 쿠키·세션을 유지한 채 페이지 로드·DOM 읽기·클릭·입력·편집 후 결과만 보고)"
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
 *  - 화면에 붙이지 않은(visibility GONE, 어떤 Window 에도 addView 하지 않은) WebView 를 하나 만들어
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
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgentString + " NOXBackground/1.37"
        }
        // 절대 화면에 붙이지 않는다 — 백그라운드 전용
        w.visibility = View.GONE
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

    /** URL 을 숨겨진 WebView 에서 연다. 페이지 로드 완료까지 기다린다. */
    suspend fun open(url: String, timeoutMs: Long = 20_000L): Boolean = withContext(Dispatchers.Main) {
        val target = url.trim()
        if (target.isEmpty()) return@withContext false
        val w = ensureWebOnMain()
        val done = withTimeout(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                w.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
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
        }
        runCatching { CookieManager.getInstance().flush() }
        delay(350L)
        done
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
        /** JS 문자열 리터럴로 안전하게 감싼다 */
        fun jsQuote(s: String): String = JSONObject.quote(s)

        /** 셀렉터가 있으면 그 요소, 없으면 글자(text)가 일치/포함되는 클릭 가능한 요소를 찾아 클릭하는 JS */
        fun clickJs(selector: String, text: String): String =
            "(function(){var el=null;var sel=${jsQuote(selector)};var t=${jsQuote(text)};" +
                "if(sel){try{el=document.querySelector(sel)}catch(e){}}" +
                "if(!el){var all=document.querySelectorAll('a,button,input,[role=button],[role=link],label,span,div');" +
                "for(var i=0;i<all.length;i++){var e=all[i];var s=(e.innerText||e.value||e.getAttribute('aria-label')||'').trim();" +
                "if(s&&(t===''||s.indexOf(t)>=0)){el=e;break;}}}" +
                "if(!el)return 'NOT_FOUND';el.scrollIntoView({block:'center'});el.click();" +
                "return 'CLICKED:'+((el.innerText||el.value||el.tagName||'').slice(0,40));})()"

        /** 셀렉터(또는 placeholder/aria-label/글자)에 해당하는 입력란에 값을 넣고 input·change 이벤트를 쏘는 JS. [text] 값은 반환하지 않는다. */
        fun typeJs(selector: String, text: String, submit: Boolean): String =
            "(function(){var el=null;var sel=${jsQuote(selector)};var v=${jsQuote(text)};" +
                "if(sel){try{el=document.querySelector(sel)}catch(e){}}" +
                "if(!el){var all=document.querySelectorAll('input,textarea,[contenteditable=true],[role=textbox]');" +
                "if(all.length===1){el=all[0];}else{for(var i=0;i<all.length;i++){var e=all[i];" +
                "var s=((e.placeholder||e.getAttribute('aria-label')||e.name||e.id||'')+'').toLowerCase();" +
                "if(sel&&s.indexOf(sel.toLowerCase())>=0){el=e;break;}if(!el&&e.offsetParent!==null){el=e;}}}}" +
                "if(!el)return 'NOT_FOUND';el.focus();" +
                "if(el.isContentEditable){el.innerText=v;}else{" +
                "var proto=el.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(proto,'value');if(d&&d.set){d.set.call(el,v);}else{el.value=v;}}" +
                "el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));" +
                (if (submit) "el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',bubbles:true}));" +
                    "el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',bubbles:true}));" +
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
