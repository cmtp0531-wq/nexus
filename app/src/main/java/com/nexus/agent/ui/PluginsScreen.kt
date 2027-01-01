package com.nexus.agent.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nexus.agent.data.PluginCategory
import com.nexus.agent.data.PluginConnection
import com.nexus.agent.data.PluginDef
import com.nexus.agent.data.PluginGroup
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.PluginVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1.0.25 — 플러그인 = 외부 서비스·앱 연동(커넥터) 104종 카탈로그.
 *  - 상단 검색창 + 카테고리 필터 칩(전체 · 연결됨 · 개발 · 문서/디자인 · 소통 · 생산성 · 미디어 · 한국생활)
 *  - LazyColumn 으로 100개가 넘어도 보이는 카드만 그린다 (렉 없음)
 *  - 하단 접이식 '기기 기본 능력 · 내장 기능'(웹 검색·날씨·캘린더·알람·연락처·문서·화면 조작·Agnes 동영상)
 */
@Composable
fun PluginsScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val states by app.plugins.states.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") }
    var builtinOpen by remember { mutableStateOf(false) }

    val onCount = remember(states, keyVer) {
        PluginRegistry.all.count { PluginRegistry.isUsable(it, states) { n -> app.secure.has(n) } }
    }

    val filteredConnectors = remember(states, query, filter) {
        val q = query.trim().lowercase()
        PluginRegistry.connectors.filter { d ->
            val passFilter = when (filter) {
                "all" -> true
                "on" -> (states[d.id] ?: d.defaultOn)
                else -> d.category?.name?.lowercase() == filter
            }
            val passQuery = q.isEmpty() || d.name.lowercase().contains(q) || d.id.contains(q) ||
                d.description.lowercase().contains(q) || d.appName.lowercase().contains(q) || d.url.lowercase().contains(q)
            passFilter && passQuery
        }
    }
    val filteredBuiltins = remember(states, query, filter) {
        if (filter != "all" && filter != "on") emptyList()
        else {
            val q = query.trim().lowercase()
            PluginRegistry.builtins.filter { d ->
                val passFilter = filter == "all" || (states[d.id] ?: d.defaultOn)
                val passQuery = q.isEmpty() || d.name.lowercase().contains(q) || d.description.lowercase().contains(q) || d.id.contains(q)
                passFilter && passQuery
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "플러그인",
            "외부 서비스·앱 연동(커넥터) ${PluginRegistry.connectors.size}종. 켜 두면 에이전트가 해당 서비스에 직접 들어가 읽고 편집·전송해요.",
            trailing = { Badge("사용 중 $onCount/${PluginRegistry.all.size}", NexusColors.Mist) },
        )
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(40) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            singleLine = true,
            placeholder = { Text("서비스 검색", fontSize = 12.5.sp) },
            leadingIcon = { GlyphIcon(Glyph.SEARCH, NexusColors.Dim, size = 15.dp) },
            textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
            shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val chips = listOf("all" to "전체", "on" to "연결됨") +
                PluginCategory.values().map { it.name.lowercase() to it.chip }
            chips.forEach { (key, label) -> SlimChip(label, filter == key) { filter = key } }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            if (filter == "all" || filter == "on") {
                PluginCategory.values().forEach { cat ->
                    val list = filteredConnectors.filter { it.category == cat }
                    if (list.isNotEmpty()) {
                        item(key = "header-${cat.name}") {
                            SectionLabel("${cat.label} · ${list.size}", Modifier.padding(top = 6.dp, bottom = 0.dp))
                        }
                        items(list, key = { it.id }) { def -> PluginCard(activity, def, go) }
                    }
                }
                if (filteredConnectors.isEmpty()) {
                    item(key = "empty") {
                        Text("검색 결과가 없어요. 다른 이름으로 찾아보세요.", color = NexusColors.Faint, fontSize = 12.5.sp, modifier = Modifier.padding(vertical = 16.dp))
                    }
                }
            } else {
                if (filteredConnectors.isEmpty()) {
                    item(key = "empty-cat") {
                        Text("이 카테고리에서 검색 결과가 없어요.", color = NexusColors.Faint, fontSize = 12.5.sp, modifier = Modifier.padding(vertical = 16.dp))
                    }
                }
                items(filteredConnectors, key = { it.id }) { def -> PluginCard(activity, def, go) }
            }

            // ── 하단 접이식: 기기 기본 능력(내장 기능) ──
            item(key = "builtin-toggle") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(13.dp)).background(NexusColors.Panel)
                        .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(13.dp))
                        .clickable { builtinOpen = !builtinOpen }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoIconBox(Glyph.PLUGIN, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("기기 기본 능력 · 내장 기능", color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "웹 검색·날씨·캘린더·알람·연락처·문서 생성·화면 조작·Agnes 동영상 (${PluginRegistry.builtins.size}종) — 외부 서비스 연동이 아니라 앱에 이미 들어 있는 기본 동작이에요.",
                            color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                    GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 15.dp, modifier = Modifier.rotate(if (builtinOpen) 180f else 0f))
                }
            }
            if (builtinOpen) {
                items(filteredBuiltins, key = { it.id }) { def -> PluginCard(activity, def, go) }
            }
        }
    }
}

@Composable
private fun PluginCard(activity: MainActivity, def: PluginDef, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val states by app.plugins.states.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val vaultVer by app.vault.version.collectAsState()
    val account by app.sync.account.collectAsState()
    val enabled = states[def.id] ?: def.defaultOn
    val hasKey = remember(keyVer, def.id) { def.keyName?.let { app.secure.has(it) } ?: true }
    val masked = remember(keyVer, def.id) { def.keyName?.let { app.secure.masked(it) }.orEmpty() }
    var keyInput by remember(def.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    // 1.0.37 — 명시적 [저장] 피드백 + 금고 로그인 저장 + 인앱 Google 로그인 연결
    var keySaved by remember(def.id) { mutableStateOf(false) }
    var vaultSaved by remember(def.id) { mutableStateOf(false) }
    var vaultOpen by remember(def.id) { mutableStateOf(false) }
    val defaultSite = remember(def.id) {
        def.url.removePrefix("https://").removePrefix("http://").removePrefix("www.").substringBefore('/').ifBlank { def.id }
    }
    var vaultSite by remember(def.id) { mutableStateOf(defaultSite) }
    var vaultUser by remember(def.id) { mutableStateOf("") }
    var vaultPass by remember(def.id) { mutableStateOf("") }
    var vaultNote by remember(def.id) { mutableStateOf("") }
    val isGoogleService = remember(def.id) {
        def.id in setOf("gmail", "google_docs", "google_drive", "google_sheets", "google_slides", "google_calendar")
    }
    val googleLinked = remember(keyVer, account, vaultVer) { app.sync.isGoogleLinked() }
    val hasVaultLogin = remember(vaultVer, def.id, defaultSite) { app.vault.find(defaultSite) != null }
    // 1.0.56 — 인앱 WebView 로그인 연동 상태 · API 토큰 연결 테스트
    val linkedSet by app.plugins.linked.collectAsState()
    val webLinked = def.id in linkedSet
    var webLoginOpen by remember(def.id) { mutableStateOf(false) }
    var checking by remember(def.id) { mutableStateOf(false) }
    var checkResult by remember(def.id) { mutableStateOf<PluginVerifier.Result?>(null) }
    LaunchedEffect(keySaved) { if (keySaved) { delay(2400); keySaved = false } }
    LaunchedEffect(vaultSaved) { if (vaultSaved) { delay(2400); vaultSaved = false } }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(NexusColors.Panel)
            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(13.dp)).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(pluginGlyph(def.glyph), size = 34.dp, icon = 17.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(def.name, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp, maxLines = 1)
                    if (def.group == PluginGroup.EXTENDED) {
                        when (def.connection) {
                            PluginConnection.API_TOKEN -> Badge("API 토큰", if (hasKey) NexusColors.Green else NexusColors.Dim)
                            PluginConnection.APP_WEB -> Badge("앱·웹 직접 조작", NexusColors.Mist)
                        }
                    }
                    val kn = def.keyName
                    if (kn != null) {
                        when {
                            hasKey && def.id != "github" -> Badge("연결됨", NexusColors.Green)
                            hasKey && def.id == "github" -> Badge("토큰 연결됨", NexusColors.Green)
                            def.keyRequired -> Badge("키 필요", NexusColors.Red)
                            else -> Badge("선택 키", NexusColors.Faint)
                        }
                    }
                }
                Text(def.description, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                if (def.group == PluginGroup.EXTENDED) {
                    val where = listOfNotNull(
                        def.appName.takeIf { it.isNotBlank() }?.let { "앱 $it" },
                        def.url.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (where.isNotBlank()) {
                        Text(where, color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            NexusSwitch(enabled) { app.plugins.setEnabled(def.id, it) }
        }

        val kn = def.keyName
        if (kn != null) {
            Spacer(Modifier.height(9.dp))
            if (def.id == "agnes_media") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (hasKey) "Agnes 동영상 키 연결됨 ($masked) · 이미지는 Google Gemini 키(나노바나나)" else "Agnes 키를 설정의 Agnes 칸에서 연결해요 (동영상 전용 · 이미지는 Google Gemini 키)",
                        color = if (hasKey) NexusColors.Dim else NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.weight(1f),
                    )
                    ClaudeButton("설정에서 연결", {
                        SettingsFocus.request("agnes")
                        go(Screen.SETTINGS)
                    }, compact = true, glyph = Glyph.KEY)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = keyInput, onValueChange = { keyInput = it },
                        modifier = Modifier.weight(1f), singleLine = true,
                        placeholder = { Text(def.keyHint.ifBlank { def.keyLabel }, fontSize = 11.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text, fontSize = 12.sp),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.width(6.dp))
                    ClaudeButton("저장", {
                        val v = keyInput.trim()
                        if (v.isNotBlank()) {
                            // 1.0.25 — Keystore 암호화 저장은 IO 스레드에서 (버튼 클릭 렉 방지)
                            scope.launch {
                                withContext(Dispatchers.IO) { app.secure.put(kn, v) }
                                keyInput = ""
                                keySaved = true
                                activity.toast("저장됐어요")
                            }
                        }
                    }, compact = true, primary = true, enabled = keyInput.isNotBlank())
                    if (keySaved) { Spacer(Modifier.width(4.dp)); Badge("저장됐어요", NexusColors.Green) }
                    // 1.0.29 — hasKey 는 keyVer 기준으로 이미 계산해 둔 값이다 (재그리기마다 SecureStore 를 다시 읽지 않는다)
                    if (hasKey) {
                        Spacer(Modifier.width(4.dp))
                        ClaudeButton("삭제", { // 1.0.111 — 확인 팝업 후 삭제
                            DeleteGuard.ask("플러그인을 삭제할까요?", "이 플러그인 연결이 삭제돼요.") { scope.launch {
                                withContext(Dispatchers.IO) { app.secure.put(kn, null) }
                                activity.toast("${def.name} 키 삭제했어요")
                            } }
                        }, compact = true)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasKey && masked.isNotBlank()) Text("저장됨 $masked", color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                    if (def.keyUrl.isNotBlank()) {
                        ClaudeButton("토큰 발급 페이지", {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(def.keyUrl))) }
                        }, compact = true, glyph = Glyph.LINK, modifier = Modifier.padding(top = 6.dp))
                    }
                    // 1.0.56 — 저장된 토큰 연결 확인 (GitHub 은 실제 /user 검증)
                    if (hasKey && def.connection == PluginConnection.API_TOKEN) {
                        ClaudeButton(if (checking) "확인 중…" else "연결 테스트", {
                            scope.launch {
                                checking = true
                                checkResult = null
                                val token = withContext(Dispatchers.IO) { app.secure.get(kn).orEmpty() }
                                checkResult = PluginVerifier.verify(app.http, def.id, kn, token)
                                checking = false
                            }
                        }, compact = true, glyph = Glyph.CHECK, modifier = Modifier.padding(top = 6.dp), enabled = !checking)
                    }
                    checkResult?.let { r ->
                        Badge(if (r.ok) "연결 확인됨" else "연결 실패", if (r.ok) NexusColors.Green else NexusColors.Red)
                    }
                }
                checkResult?.let { r ->
                    Text(r.message, color = if (r.ok) NexusColors.Green else NexusColors.Amber, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
                if (!def.keyRequired) {
                    Text(
                        if (def.connection == PluginConnection.API_TOKEN) "토큰을 연결하면 실제 편집 API(github_edit 등)를 바로 써요. 토큰이 없으면 앱·웹을 열어 화면에서 직접 처리해요."
                        else "토큰 없이도 앱·웹을 열어 화면 조작으로 직접 편집할 수 있어요.",
                        color = NexusColors.Faint, fontSize = 11.sp, lineHeight = 15.5.sp, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        } else if (def.group == PluginGroup.EXTENDED && def.connection == PluginConnection.APP_WEB) {
            Spacer(Modifier.height(5.dp))
            Text(
                "토큰 없이 켜기만 하면 에이전트가 이 앱·웹으로 바로 들어가 화면을 보며 직접 편집·실행해요.",
                color = NexusColors.Faint, fontSize = 11.sp, lineHeight = 15.5.sp,
            )
        }

        // ── 1.0.37 로그인 통합: 금고 저장 / 인앱 로그인 연결 / Google 한 번 로그인으로 Gmail·Docs·Drive 자동 갱신 ──
        if (def.group == PluginGroup.EXTENDED) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ClaudeButton("로그인 정보 저장(금고)", { vaultOpen = !vaultOpen }, compact = true, primary = !hasVaultLogin, glyph = Glyph.KEY)
                ClaudeButton("인앱 로그인 연결", {
                    if (isGoogleService) {
                        scope.launch {
                            runCatching { app.sync.connectGoogleForPlugins(activity) }
                                .onSuccess { email ->
                                    vaultSaved = true
                                    activity.toast("저장됐어요 · Google 연결(${email.substringBefore('@')}) — 지메일·독스·드라이브 자동 갱신")
                                }
                                .onFailure { e -> activity.toast("Google 연결 실패: ${e.message?.take(80)}") }
                        }
                    } else {
                        // 1.0.56 — 말로만 금고 입력창을 여는 대신 실제 인앱 WebView 로그인 다이얼로그를 띄운다 (쿠키 세션 유지)
                        webLoginOpen = true
                    }
                }, compact = true, glyph = Glyph.LINK)
                if (isGoogleService && googleLinked) Badge("Google 연결됨", NexusColors.Green)
                if (isGoogleService && !googleLinked) Badge("Google 재연결 필요", NexusColors.Amber)
                if (webLinked) Badge("웹 로그인 연동됨", NexusColors.Green)
                if (hasVaultLogin) Badge("금고 저장됨", NexusColors.Green)
                if (vaultSaved) Badge("저장됐어요", NexusColors.Green)
            }
            if (isGoogleService) {
                Text(
                    if (googleLinked) "한 번 Google 로그인해 두면 지메일·독스·드라이브·시트가 매번 재로그인을 요구하지 않고 같은 토큰을 자동 갱신하며 이어 써요."
                    else "Google 토큰이 없거나 만료됐어요. [인앱 로그인 연결]을 눌러 다시 연결해 주세요.",
                    color = if (googleLinked) NexusColors.Faint else NexusColors.Amber, fontSize = 11.sp, lineHeight = 15.5.sp, modifier = Modifier.padding(top = 4.dp),
                )
            }
            // 1.0.56 — 인앱 WebView 로그인 (def.url 로드 · CookieManager 세션 유지 · 완료 시 연동 상태 저장)
            if (webLoginOpen) {
                AlertDialog(
                    onDismissRequest = { webLoginOpen = false },
                    title = { Text("${def.name} 로그인", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                    text = {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                "앱 안에서 로그인하면 세션 쿠키가 유지돼 다음부터 바로 연결돼요. 로그인을 마치고 [로그인 완료]를 눌러 주세요.",
                                color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(bottom = 6.dp),
                            )
                            AndroidView(
                                modifier = Modifier.fillMaxWidth().height(400.dp),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.databaseEnabled = true
                                        CookieManager.getInstance().setAcceptCookie(true)
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                        webViewClient = WebViewClient()
                                        loadUrl(def.url.ifBlank { "https://www.google.com" })
                                    }
                                },
                            )
                        }
                    },
                    confirmButton = {
                        ClaudeButton("로그인 완료", {
                            val cookies = runCatching { CookieManager.getInstance().getCookie(def.url.ifBlank { "https://www.google.com" }) }.getOrNull()
                            if (!cookies.isNullOrBlank()) {
                                app.plugins.setWebLinked(def.id, true)
                                vaultSaved = true
                                activity.toast("${def.name} 로그인 연동됨")
                            } else {
                                activity.toast("아직 로그인이 안 된 것 같아요. 로그인 후 다시 눌러 주세요")
                            }
                            webLoginOpen = false
                        }, compact = true, primary = true, glyph = Glyph.CHECK)
                    },
                    dismissButton = { ClaudeButton("닫기", { webLoginOpen = false }, compact = true) },
                )
            }
            if (vaultOpen) {
                Spacer(Modifier.height(7.dp))
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(NexusColors.Panel2).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("암호화 금고에 로그인 저장", color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = vaultSite, onValueChange = { vaultSite = it.take(40) }, modifier = Modifier.weight(1f), singleLine = true,
                            placeholder = { Text("사이트", fontSize = 11.5.sp) },
                            textStyle = NexusType.BodySoft.copy(color = NexusColors.Text, fontSize = 12.sp),
                            shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                        )
                        OutlinedTextField(
                            value = vaultUser, onValueChange = { vaultUser = it.take(120) }, modifier = Modifier.weight(1f), singleLine = true,
                            placeholder = { Text("아이디·이메일", fontSize = 11.5.sp) },
                            textStyle = NexusType.BodySoft.copy(color = NexusColors.Text, fontSize = 12.sp),
                            shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = vaultPass, onValueChange = { vaultPass = it.take(200) }, modifier = Modifier.weight(1f), singleLine = true,
                            placeholder = { Text("비밀번호", fontSize = 11.5.sp) },
                            textStyle = NexusType.BodySoft.copy(color = NexusColors.Text, fontSize = 12.sp),
                            visualTransformation = PasswordVisualTransformation(),
                            shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                        )
                        OutlinedTextField(
                            value = vaultNote, onValueChange = { vaultNote = it.take(200) }, modifier = Modifier.weight(1f), singleLine = true,
                            placeholder = { Text("메모 (선택)", fontSize = 11.5.sp) },
                            textStyle = NexusType.BodySoft.copy(color = NexusColors.Text, fontSize = 12.sp),
                            shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("저장", {
                            val site = vaultSite.trim()
                            if (site.isNotBlank()) {
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.vault.save(site, vaultUser, vaultPass, vaultNote) }
                                    vaultPass = ""; vaultUser = ""; vaultNote = ""
                                    vaultSaved = true
                                    activity.toast("저장됐어요")
                                }
                            }
                        }, primary = true, glyph = Glyph.CHECK, compact = true, enabled = vaultSite.isNotBlank())
                        ClaudeButton("닫기", { vaultOpen = false }, compact = true)
                        Text("AES-GCM 암호화 · AI에는 자리표시자만", color = NexusColors.Faint, fontSize = 10.5.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // 기기 권한이 필요한 내장 플러그인은 바로 권한을 요청할 수 있게 한다
        if (def.id == "contacts" || def.id == "calendar") {
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (def.id == "contacts") "연락처·위치 권한이 필요해요" else "캘린더 권한이 필요해요",
                    color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.weight(1f),
                )
                if (def.id == "contacts") {
                    ClaudeButton("권한 허용", {
                        activity.permissionLauncher.launch(
                            arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                        )
                    }, compact = true, glyph = Glyph.PIN)
                } else {
                    ClaudeButton("권한 설정", { go(Screen.DEVICE) }, compact = true, glyph = Glyph.GEAR)
                }
            }
        }
    }
}
