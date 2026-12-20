package com.nexus.agent.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.BuildConfig
import com.nexus.agent.agent.AgnesApi
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.VideoRouting
import com.nexus.agent.agent.ZhipuVideoApi
import com.nexus.agent.ai.CloudflareImageApi
import com.nexus.agent.ai.ImageRouting
import com.nexus.agent.ai.NanoBananaApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 1.0.23 — 설정 첫 화면: 맨 위 Agnes API 키(연결하기 직행 대상) + 계정·작업공간·에이전트 설정 */
@Composable
fun SettingsHub(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val scope = rememberCoroutineScope()
    val connected by NexusAccessibilityService.connected.collectAsState()
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val memory by app.memory.items.collectAsState()
    val history by app.history.items.collectAsState()
    val account by app.sync.account.collectAsState()
    val remoteTrusted by app.sync.remoteTrusted.collectAsState()
    // 1.0.36 — 모델을 바꾸면 routingMode·singleModelKey 까지 remember 키에 묶여 요약 글자가 즉시 바뀐다
    val routingMode = remember(ver) { app.settings.routingMode }
    val singleKey = remember(ver) { app.settings.singleModelKey }
    val engine = remember(ver, keyVer, routingMode, singleKey) {
        val n = app.router.candidates().size
        when {
            n == 0 -> "키 필요"
            routingMode == "single" -> app.router.candidates().firstOrNull()?.let { app.catalog.labelFor(it) }?.take(22) ?: "단일"
            else -> "자동 · ${n}개"
        }
    }
    val scroll = rememberScrollState()
    val agnesFocus = remember { FocusRequester() }
    var agnesKey by remember { mutableStateOf("") }
    var agnesHighlight by remember { mutableStateOf(false) }
    val hasAgnes = remember(keyVer) { app.secure.has(AgnesApi.KEY_NAME) }
    val maskedAgnes = remember(keyVer) { app.secure.masked(AgnesApi.KEY_NAME) }
    // 1.0.25 — 나노바나나(Google Gemini) 이미지 생성용 Gemini API 키 칸
    val geminiFocus = remember { FocusRequester() }
    var geminiKey by remember { mutableStateOf("") }
    var geminiHighlight by remember { mutableStateOf(false) }
    val hasGemini = remember(keyVer) { app.secure.has(NanoBananaApi.KEY_NAME) }
    val maskedGemini = remember(keyVer) { app.secure.masked(NanoBananaApi.KEY_NAME) }
    // 1.0.33 — Zhipu CogVideoX-Flash (무료 동영상 폴백) API 키 입력 칸
    val zhipuFocus = remember { FocusRequester() }
    var zhipuKey by remember { mutableStateOf("") }
    val hasZhipu = remember(keyVer) { app.secure.has(ZhipuVideoApi.KEY_NAME) }
    val maskedZhipu = remember(keyVer) { app.secure.masked(ZhipuVideoApi.KEY_NAME) }
    // 1.0.26 — 무료 이미지 엔진: Cloudflare Workers AI (Account ID · API Token) 입력 칸
    val cfAccFocus = remember { FocusRequester() }
    var cfAccount by remember { mutableStateOf("") }
    var cfToken by remember { mutableStateOf("") }
    var cfHighlight by remember { mutableStateOf(false) }
    val hasCfAccount = remember(keyVer) { app.secure.has(CloudflareImageApi.KEY_ACCOUNT) }
    val hasCfToken = remember(keyVer) { app.secure.has(CloudflareImageApi.KEY_TOKEN) }
    val maskedCfAccount = remember(keyVer) { app.secure.masked(CloudflareImageApi.KEY_ACCOUNT) }
    val maskedCfToken = remember(keyVer) { app.secure.masked(CloudflareImageApi.KEY_TOKEN) }

    // 동영상 탭의 "API 연결하기" → Agnes 칸, 이미지 탭·안내의 "API 연결하기" → Google Gemini / Cloudflare 칸으로 스크롤 + 포커스 + 강조
    LaunchedEffect(Unit) {
        if (SettingsFocus.consume("agnes")) {
            agnesHighlight = true
            runCatching { scroll.animateScrollTo(0) }
            delay(200)
            runCatching { agnesFocus.requestFocus() }
            delay(2600)
            agnesHighlight = false
        } else if (SettingsFocus.consume("gemini")) {
            geminiHighlight = true
            runCatching { scroll.animateScrollTo(320) }
            delay(200)
            runCatching { geminiFocus.requestFocus() }
            delay(2600)
            geminiHighlight = false
        } else if (SettingsFocus.consume("cloudflare")) {
            cfHighlight = true
            runCatching { scroll.animateScrollTo(900) }
            delay(200)
            runCatching { cfAccFocus.requestFocus() }
            delay(2600)
            cfHighlight = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 28.dp)) {
            ClaudePageHeader("설정", "API 키 · 계정 · 작업공간 · 에이전트 설정을 한곳에서 정리해요.")

            // ── Agnes AI API 키 (동영상·이미지 탭에서 바로 연결하러 오는 곳) ──
            val cardShape = RoundedCornerShape(14.dp)
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(cardShape).background(NexusColors.Panel)
                    .border(if (agnesHighlight) 1.dp else 0.6.dp, if (agnesHighlight) NexusColors.Mist.copy(alpha = 0.8f) else NexusColors.Hairline, cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.KEY, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Agnes AI · API 키", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                            if (hasAgnes) Badge("연결됨 $maskedAgnes", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                        }
                        Text("동영상 전용 · agnes-video-2.5-flash (이미지는 나노바나나가 맡아요)", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text(AgnesApi.FREE_NOTE, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = agnesKey, onValueChange = { agnesKey = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(agnesFocus),
                    singleLine = true,
                    placeholder = { Text("Agnes API 키 붙여넣기", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("저장", {
                        val v = agnesKey.trim()
                        if (v.isNotBlank()) {
                            // 1.0.29 — Keystore 암호화 저장은 IO 스레드에서 (버튼 클릭 렉 방지)
                            agnesKey = ""
                            scope.launch {
                                withContext(Dispatchers.IO) { app.secure.put(AgnesApi.KEY_NAME, v) }
                                activity.toast("Agnes AI 키를 저장했어요")
                            }
                        }
                    }, primary = true, glyph = Glyph.CHECK, enabled = agnesKey.isNotBlank())
                    if (hasAgnes) ClaudeButton("삭제", {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.secure.put(AgnesApi.KEY_NAME, null) }
                            activity.toast("Agnes 키를 삭제했어요")
                        }
                    }, compact = true)
                    ClaudeButton("발급 페이지", {
                        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AgnesApi.KEY_URL))) }
                    }, compact = true, glyph = Glyph.LINK)
                }
            }

            // ── 1.0.33 Zhipu CogVideoX-Flash (무료 폴백) 동영상 API 키 · 동영상 엔진 선택 ──
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(cardShape).background(NexusColors.Panel)
                    .border(0.6.dp, NexusColors.Hairline, cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.VIDEO, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Zhipu CogVideoX-Flash (무료 폴백)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                            if (hasZhipu) Badge("연결됨 $maskedZhipu", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                        }
                        Text("무료 동영상 · cogvideox-flash · Agnes 대기열 혼잡(503) 시 자동 전환", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    "Agnes 무료 대기열이 꽉 찼을 때(HTTP 503) 무료 Zhipu CogVideoX-Flash로 대신 만들어요. 키를 넣으면 자동 폴백이 켜져요.",
                    color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = zhipuKey, onValueChange = { zhipuKey = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(zhipuFocus),
                    singleLine = true,
                    placeholder = { Text("Zhipu API 키 붙여넣기", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("저장", {
                        val v = zhipuKey.trim()
                        if (v.isNotBlank()) {
                            zhipuKey = ""
                            scope.launch {
                                withContext(Dispatchers.IO) { app.secure.put(ZhipuVideoApi.KEY_NAME, v) }
                                activity.toast("Zhipu 키를 저장했어요")
                            }
                        }
                    }, primary = true, glyph = Glyph.CHECK, enabled = zhipuKey.isNotBlank())
                    if (hasZhipu) ClaudeButton("삭제", {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.secure.put(ZhipuVideoApi.KEY_NAME, null) }
                            activity.toast("Zhipu 키를 삭제했어요")
                        }
                    }, compact = true)
                    ClaudeButton("Zhipu 키 발급", {
                        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ZhipuVideoApi.KEY_URL))) }
                    }, compact = true, glyph = Glyph.LINK)
                }
                Spacer(Modifier.height(10.dp))
                Text("동영상 엔진", color = NexusColors.Faint, fontSize = 11.5.sp)
                Spacer(Modifier.height(5.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    VideoRouting.OPTIONS.forEach { o ->
                        val on = app.settings.videoEngine == o.id
                        SlimChip(o.label, on) { app.settings.videoEngine = o.id }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(VideoRouting.optionHint(app.settings.videoEngine), color = NexusColors.Faint, fontSize = 11.5.sp)
            }

            // ── Google Gemini API 키 (나노바나나 이미지 생성 · 이미지 탭에서 바로 연결하러 오는 곳) ──
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(cardShape).background(NexusColors.Panel)
                    .border(if (geminiHighlight) 1.dp else 0.6.dp, if (geminiHighlight) NexusColors.Mist.copy(alpha = 0.8f) else NexusColors.Hairline, cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.PHOTO, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Google Gemini · API 키 (나노바나나 이미지)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                            if (hasGemini) Badge("연결됨 $maskedGemini", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                        }
                        Text("이미지 생성은 나노바나나(${NanoBananaApi.DEFAULT_MODEL} 등)가 맡아요 · AI 엔진의 Google Gemini 키와 같은 칸", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text("나노바나나로 이미지를 만들려면 Google Gemini API 키가 있어요. AI 엔진에서 이미 Gemini 를 쓰고 있다면 키를 다시 넣을 필요 없어요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = geminiKey, onValueChange = { geminiKey = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(geminiFocus),
                    singleLine = true,
                    placeholder = { Text("Google Gemini API 키 붙여넣기", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("저장", {
                        val v = geminiKey.trim()
                        if (v.isNotBlank()) {
                            geminiKey = ""
                            scope.launch {
                                withContext(Dispatchers.IO) { app.secure.put(NanoBananaApi.KEY_NAME, v) }
                                app.router.resetCooldowns()
                                activity.toast("Google Gemini 키를 저장했어요")
                            }
                        }
                    }, primary = true, glyph = Glyph.CHECK, enabled = geminiKey.isNotBlank())
                    if (hasGemini) ClaudeButton("삭제", {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.secure.put(NanoBananaApi.KEY_NAME, null) }
                            activity.toast("Google Gemini 키를 삭제했어요")
                        }
                    }, compact = true)
                    ClaudeButton("발급 페이지", {
                        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(NanoBananaApi.KEY_URL))) }
                    }, compact = true, glyph = Glyph.LINK)
                }
            }

            // ── Cloudflare Workers AI (무료 FLUX 이미지 · 1.0.26) ──
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(cardShape).background(NexusColors.Panel)
                    .border(if (cfHighlight) 1.dp else 0.6.dp, if (cfHighlight) NexusColors.Mist.copy(alpha = 0.8f) else NexusColors.Hairline, cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.PHOTO, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Cloudflare Workers AI · FLUX 이미지 (무료 ~170장/일)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25.sp))
                            if (hasCfAccount && hasCfToken) Badge("연결됨", NexusColors.Mist) else Badge("키 없음", NexusColors.Faint)
                        }
                        Text("@cf/black-forest-labs/flux-1-schnell · Account ID + API Token (Workers AI 권한)", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text("나노바나나(Gemini)가 한도(429)·키 없음으로 실패하면 이 Cloudflare FLUX로 자동 폴백하고, 키가 없거나 실패하면 Pollinations(키 없이 무료)로 자동으로 넘어가요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = cfAccount, onValueChange = { cfAccount = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(cfAccFocus),
                    singleLine = true,
                    placeholder = { Text("Account ID (32자리)", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = cfToken, onValueChange = { cfToken = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Workers AI API Token", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                if (hasCfAccount || hasCfToken) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "저장됨 · Account ID " + (if (hasCfAccount) maskedCfAccount else "없음") + " · API Token " + (if (hasCfToken) maskedCfToken else "없음"),
                        color = NexusColors.Faint, fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("저장", {
                        val acc = cfAccount.trim()
                        val tok = cfToken.trim()
                        if (acc.isNotEmpty() || tok.isNotEmpty()) {
                            cfAccount = ""; cfToken = ""
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (acc.isNotEmpty()) app.secure.put(CloudflareImageApi.KEY_ACCOUNT, acc)
                                    if (tok.isNotEmpty()) app.secure.put(CloudflareImageApi.KEY_TOKEN, tok)
                                }
                                activity.toast("Cloudflare Workers AI 키를 저장했어요")
                            }
                        }
                    }, primary = true, glyph = Glyph.CHECK, enabled = cfAccount.isNotBlank() || cfToken.isNotBlank())
                    if (hasCfAccount || hasCfToken) ClaudeButton("삭제", {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                app.secure.put(CloudflareImageApi.KEY_ACCOUNT, null)
                                app.secure.put(CloudflareImageApi.KEY_TOKEN, null)
                            }
                            activity.toast("Cloudflare 키를 삭제했어요")
                        }
                    }, compact = true)
                    ClaudeButton("발급 페이지", {
                        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CloudflareImageApi.KEY_URL))) }
                    }, compact = true, glyph = Glyph.LINK)
                }
                Spacer(Modifier.height(4.dp))
                Text("발급: dash.cloudflare.com → AI → Workers AI → Use REST API 에서 Account ID·API Token 확인", color = NexusColors.Faint, fontSize = 11.sp)
            }

            // ── 이미지 생성 엔진 선택 (1.0.26) ──
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(cardShape).background(NexusColors.Panel)
                    .border(0.6.dp, NexusColors.Hairline, cardShape)
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.SPARKLE, size = 32.dp, icon = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("이미지 생성 엔진", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Text("자동(기본): 나노바나나 → Cloudflare FLUX → Pollinations 순서로 실패 시 자동 폴백", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ImageRouting.OPTIONS.forEach { o ->
                        val on = app.settings.imageEngine == o.id
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).bouncyClick { app.settings.imageEngine = o.id }
                                .background(if (on) NexusColors.Mist.copy(alpha = 0.14f) else NexusColors.Panel2)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.width(16.dp).height(16.dp).clip(RoundedCornerShape(50))
                                    .background(if (on) NexusColors.Mist else NexusColors.Panel3),
                                contentAlignment = Alignment.Center,
                            ) { if (on) Box(Modifier.width(6.dp).height(6.dp).clip(RoundedCornerShape(50)).background(NexusColors.Bg)) }
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(o.label, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                Text(o.hint, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 1.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("지금 설정: ${ImageRouting.optionLabel(app.settings.imageEngine)}", color = NexusColors.Faint, fontSize = 11.sp)
            }

            GroupBox {
                GroupRow(Glyph.CLOUD, NexusColors.Cyan, "구글 계정 · 동기화 · 원격 제어",
                    when {
                        account == null -> "로그인 필요"
                        remoteTrusted -> account!!.email.substringBefore('@') + " · 인증됨"
                        else -> account!!.email.substringBefore('@')
                    },
                ) { go(Screen.CLOUD) }
                GroupRow(Glyph.SPARKLE, NexusColors.Accent, "AI 엔진", engine) { go(Screen.MODELS) }
                GroupRow(
                    Glyph.TOUCH, if (connected) NexusColors.Green else NexusColors.Red,
                    "화면 제어 권한", if (connected) "켜짐" else "꺼짐", divider = false,
                ) { go(Screen.DEVICE) }
            }
            GroupBox {
                GroupRow(Glyph.PROJECT, NexusColors.Dim, "프로젝트", "${app.projects.items.collectAsState().value.size}개") { go(Screen.PROJECTS) }
                GroupRow(Glyph.LIBRARY, NexusColors.Dim, "라이브러리", "${app.library.items.collectAsState().value.size}개") { go(Screen.LIBRARY) }
                GroupRow(Glyph.PLUGIN, NexusColors.Dim, "플러그인", "${app.plugins.states.collectAsState().value.count { it.value }}개 켜짐") { go(Screen.PLUGINS) }
                GroupRow(Glyph.SCHEDULE, NexusColors.Dim, "예약", "${app.schedules.items.collectAsState().value.count { it.enabled }}개 켜짐", divider = false) { go(Screen.SCHEDULES) }
            }
            GroupBox {
                GroupRow(Glyph.WAVE, NexusColors.Amber, "에이전트 이름·성격·음성", "${app.settings.agentNameOr()} · ${app.settings.personalityLabel()}") { go(Screen.PREFS) }
                GroupRow(Glyph.BOOK, NexusColors.Violet, "기억", "${memory.size}개") { go(Screen.MEMORY) }
                GroupRow(Glyph.CLOCK, NexusColors.Cyan, "작업 기록", "${history.size}개") { go(Screen.HISTORY) }
                GroupRow(Glyph.LIST, NexusColors.Dim, "최근 작업 단계", divider = false) { go(Screen.TASKS) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "NOX ${BuildConfig.VERSION_NAME}",
                color = NexusColors.Faint, fontSize = 11.5.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
            )
        }
    }
}
