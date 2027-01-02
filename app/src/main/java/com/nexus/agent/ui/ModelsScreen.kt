package com.nexus.agent.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.CustomProvider
import com.nexus.agent.ai.LocalAiPresets
import com.nexus.agent.ai.ModelAutoOffPolicy
import com.nexus.agent.ai.ModelInfo
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.ModelStatus
import com.nexus.agent.ai.Provider
import com.nexus.agent.ai.Providers
import com.nexus.agent.data.LocalModelStore
import com.nexus.agent.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1.0.47 — 모델 한번에 모두 선택/해제 (순수 로직 · 단위 테스트 대상).
 * API 키를 넣어 실제로 쓸 수 있는 모델 목록의 헤더·프로바이더 섹션·모델 선택 창 옆의 원터치 토글이 쓴다.
 */
object ChainBulk {
    /** 전체 체인을 한 번에 켜거나 끈다 */
    fun setAll(chain: List<ChainItem>, on: Boolean): List<ChainItem> = chain.map { it.copy(enabled = on) }

    /** 한 제공업체의 모델만 한 번에 켜거나 끈다 */
    fun setProvider(chain: List<ChainItem>, providerId: String, on: Boolean): List<ChainItem> =
        chain.map { if (it.providerId == providerId) it.copy(enabled = on) else it }

    fun allEnabled(items: List<ChainItem>): Boolean = items.isNotEmpty() && items.all { it.enabled }

    /** 지금 누르면 될 토글 이름: 전부 켜져 있으면 "모두 해제", 아니면 "모두 선택" */
    fun label(items: List<ChainItem>): String = if (allEnabled(items)) "모두 해제" else "모두 선택"

    /** 불러온 모델 목록 중 체인에 없는 것을 추가한다 (이미 있는 모델은 그대로) */
    fun addMissing(chain: List<ChainItem>, providerId: String, models: List<ModelInfo>): List<ChainItem> {
        val have = chain.filter { it.providerId == providerId }.map { it.modelId }.toSet()
        return chain + models.filter { it.id !in have }.map { ChainItem(providerId, it.id, it.vision) }
    }

    /** 이 제공업체 모델 중 [models] 에 해당하는 것만 체인에서 뺀다 */
    fun removeModels(chain: List<ChainItem>, providerId: String, models: List<ModelInfo>): List<ChainItem> {
        val drop = models.map { it.id }.toSet()
        return chain.filterNot { it.providerId == providerId && it.modelId in drop }
    }
}

/**
 * 1.0.19 — 설정(모델) 화면 렉 제거:
 *  - 전체를 LazyColumn 으로 바꿔 제공업체 카드는 보이는 것만 그린다 (고유 key).
 *  - 1초마다 화면 전체를 다시 그리던 시계를 없애고, '쉬는 중 N초'만 작은 컴포저블에서 따로 센다.
 *  - 체인 라벨·키 보유·오늘 사용량은 설정 버전이 바뀔 때만 remember 로 다시 계산한다.
 *  - API 키 입력칸은 입력 중 trim/전체 재그리기를 하지 않고 저장할 때만 다듬는다.
 */
@Composable
fun ModelsScreen(activity: MainActivity) {
    val app = activity.app
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val status by app.router.status.collectAsState()
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf<Provider?>(null) }
    var testResult by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    val s = app.settings
    // 1.0.36 — 설정 버전(ver) + 체인·라우팅 값 자체를 remember 키로 묶어 모델을 바꾸는 즉시 글자·체크가 갱신되게 한다
    val routingMode = remember(ver) { s.routingMode }
    val singleModelKey = remember(ver) { s.singleModelKey }
    val chain = remember(ver, routingMode, singleModelKey) { s.chain }
    // 1.0.40 — 온디바이스 로컬 AI 는 아래 전용 카드에서 다루므로 일반 API 키 카드 목록에서는 뺀다
    val providers = remember(ver, keyVer) { app.catalog.allProviders().filter { it.id != Providers.LOCAL_ONDEVICE_ID } }
    val labels = remember(ver, keyVer, chain, routingMode, singleModelKey) { chain.associate { it.key to app.catalog.labelFor(it) } }
    val providerHasKey = remember(providers, ver, keyVer) { providers.associate { it.id to app.catalog.hasKey(it) } }
    val usage = remember(ver, chain) { chain.associate { it.key to s.usageToday(it.key) } }
    // 1.0.126 — 자동 비활성화 사유 칩 (오류 3회로 자동 꺼짐 · 지연 6초+로 자동 꺼짐 · 404 지원 안 함)
    val autoOffReasons = remember(ver, chain) { s.autoOffReasons }
    val smartRouting = remember(ver) { s.smartRouting }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "title") {
            ScreenTitle("AI 엔진", "여러 무료 AI 를 묶어서 씁니다. 한 곳이 한도에 걸리면 이어서 다음 모델이 맡습니다.")
        }
        item(key = "local-ondevice") { LocalOnDeviceCard(activity) }
        item(key = "pc-local-ai") { PcLocalAiCard(activity) }
        item(key = "info") { FreeInfoCard() }
        item(key = "mode") {
            SectionCard("작동 방식") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(selected = routingMode == "auto", onClick = { s.routingMode = "auto" }, label = { Text("자동 (추천)") })
                    FilterChip(selected = routingMode == "single", onClick = {
                        if (s.singleModelKey.isBlank()) chain.firstOrNull { it.enabled }?.let { s.singleModelKey = it.key }
                        s.routingMode = "single"
                    }, label = { Text("모델 하나만") })
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (routingMode == "auto") "아래 순서대로 시도합니다. 요청 한도(429)·하루 한도·오류가 나면 그 모델은 잠시 쉬게 하고 바로 다음 모델로 넘어갑니다."
                    else "아래 목록에서 동그라미로 고른 모델 하나만 씁니다.",
                    fontSize = 13.sp, color = NexusColors.Dim
                )
                // 1.0.36 — 분야별 AI 강점 프로필 기반 스마트 모델 자동 배정
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("스마트 모델 자동 배정", color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "작업 분야(코딩·글쓰기·학습·빠른 검색·비평/QA)에 맞춰 등록된 모델 중 강점이 높은 모델을 자동으로 고릅니다. 채팅 상태 줄에 선택 이유가 표시돼요.",
                            color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 16.sp,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(checked = smartRouting, onCheckedChange = { s.smartRouting = it })
                }
            }
        }
        item(key = "chain") {
            SectionCard("모델 순서", "위에 있을수록 먼저 씁니다. 키를 넣지 않은 회사의 모델은 건너뜁니다.") {
                // 1.0.47 — API 키로 실제 쓸 수 있는 모델을 한 번에 모두 선택/해제
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "사용할 모델 ${chain.count { it.enabled }}/${chain.size}개",
                        color = NexusColors.Dim, fontSize = 12.5.sp, modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { s.chain = ChainBulk.setAll(chain, !ChainBulk.allEnabled(chain)) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) { Text(ChainBulk.label(chain), fontSize = 12.5.sp) }
                }
                chain.forEachIndexed { idx, item ->
                    key(item.key) {
                        ChainRow(
                            item = item, idx = idx, total = chain.size,
                            label = labels[item.key] ?: app.catalog.labelFor(item),
                            hasKey = providerHasKey[item.providerId] ?: false,
                            st = status[item.key],
                            usage = usage[item.key] ?: 0,
                            autoOffReason = autoOffReasons[item.key],
                            singleMode = routingMode == "single",
                            singleSelected = singleModelKey == item.key,
                            testText = testResult[item.key],
                            onEnabled = { on ->
                                // 1.0.126 — 사용자가 다시 켜면 사유·실패 카운트·모델 상태를 초기화한다
                                if (on) app.router.onModelEnabledByUser(item.key)
                                s.chain = chain.toMutableList().also { it[idx] = item.copy(enabled = on) }
                            },
                            onSingle = { s.singleModelKey = item.key },
                            onTest = {
                                testResult = testResult + (item.key to "시험 중…")
                                scope.launch { val r = app.router.test(item); testResult = testResult + (item.key to r) }
                            },
                            onMove = { delta ->
                                s.chain = chain.toMutableList().also { l ->
                                    val j = idx + delta
                                    val t = l[idx]; l[idx] = l[j]; l[j] = t
                                }
                            },
                            onToggleVision = { s.chain = chain.toMutableList().also { it[idx] = item.copy(vision = !item.vision) } },
                            onRemove = { s.chain = chain.filterIndexed { i, _ -> i != idx } },
                        )
                    }
                    HorizontalDivider(color = NexusColors.Line)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { s.chain = Providers.recommendedChain() }) { Text("추천 순서로 초기화") }
                    TextButton(onClick = { app.router.resetCooldowns() }) { Text("쉬는 중 모두 해제") }
                }
            }
        }
        item(key = "providers-title") {
            Column {
                Text(
                    "AI 제공업체와 API 키", fontWeight = FontWeight.Bold, fontSize = 18.sp,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                Text("키는 이 기기 안에 Android Keystore 로 암호화해서 저장되며 APK 에는 들어 있지 않습니다.", fontSize = 13.sp, color = NexusColors.Dim)
            }
        }
        items(providers, key = { it.id }, contentType = { "provider" }) { p ->
            ProviderCard(activity, p, onPick = { picker = p }, onAddManual = { id ->
                if (id.isNotBlank() && chain.none { it.providerId == p.id && it.modelId == id }) {
                    s.chain = chain + ChainItem(p.id, id, Providers.guessVision(p.id, id))
                }
            })
        }
        item(key = "search-api-keys") { SearchApiKeysCard(activity) }
        item(key = "custom-provider") { CustomProviderCard(activity) }
    }

    picker?.let { p ->
        ModelPickerDialog(activity, p, onDismiss = { picker = null }, onAdd = { m ->
            val cur = s.chain
            if (cur.none { it.providerId == p.id && it.modelId == m.id }) {
                s.chain = cur + ChainItem(p.id, m.id, m.vision)
                activity.toast("추가됨: ${m.id}")
            } else activity.toast("이미 목록에 있습니다")
        })
    }
}

/** 무료 AI 조사 요약 — 접어 두는 카드. 펼침 상태가 화면 전체를 다시 그리지 않도록 따로 둔다. */
@Composable
private fun FreeInfoCard() {
    var showInfo by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(18.dp)).clickable { showInfo = !showInfo }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("무료 AI 한도 요약 (2026년 12월)", color = NexusColors.Accent, fontSize = 15.sp, modifier = Modifier.weight(1f))
        // 1.0.42 — 접힘 = 아래(), 펼침 = 위()
        GlyphIcon(Glyph.DOWN, NexusColors.Accent, size = 16.dp, modifier = Modifier.rotate(if (showInfo) 180f else 0f))
    }
    AnimatedVisibility(showInfo) {
        SectionCard("무료 AI 엔진 조사 요약", "무료 한도는 회사 사정에 따라 자주 바뀝니다. 키를 여러 회사에 넣어 둘수록 한도에 덜 걸립니다.") {
            val rows = remember {
                listOf(
                    Triple("Google Gemini", "정확도 최고 · 화면 이미지 분석", "Flash 하루 ~20회, Flash-Lite 하루 ~500회 (프로젝트별)"),
                    Triple("NVIDIA NIM", "오픈 모델 다수 · 비전 모델 있음", "분당 ~40회, 하루 한도 없음(보고)"),
                    Triple("Groq", "가장 빠름 · 텍스트 전용", "모델별 분당 30회, 하루 1,000회 (축소 보고 있음)"),
                    Triple("OpenRouter", "무료 모델 자동 선택 · 비전", "분당 20회, 하루 50회 (10달러 충전 계정 1,000회)"),
                    Triple("Mistral", "한국어 무난 · 비전", "Free 모드, 낮은 한도"),
                    Triple("Cerebras", "매우 빠름", "체험 크레딧 방식(30일)으로 바뀐 것으로 보고"),
                    Triple("Z.ai (GLM)", "GLM 시리즈 · 한국어 양호", "Flash 모델 무료, 유료는 크레딧"),
                    Triple("Cloudflare Workers AI", "계정 ID + API 토큰 필요", "하루 무료 뉴런(neuron) 한도"),
                    Triple("OpenAI · Anthropic", "GPT · Claude 유료 모델", "크레딧 충전한 키 필요"),
                    Triple("DeepSeek", "deepseek-chat / reasoner", "아주 저렴한 유료"),
                )
            }
            rows.forEach { (name, good, limit) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(name, Modifier.width(130.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(good, Modifier.weight(1f), fontSize = 13.sp, color = NexusColors.Dim)
                    Text(limit, Modifier.weight(1.3f), fontSize = 13.sp, color = NexusColors.Cyan)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "추천: Gemini(정확도) + NVIDIA(넉넉한 한도) + Groq(속도) 세 곳의 키를 넣고 '자동'으로 쓰세요. " +
                    "'화면' 표시는 화면 캡처 이미지를 볼 수 있는 모델입니다. " +
                    "기본 카탈로그만 ${Providers.defaultModelCount}종이고, 키를 넣고 '모델 목록 보기'에서 '새로 불러오기'를 누르면 각 회사 API 의 전체 목록(수백 개)을 받아옵니다.",
                fontSize = 13.sp, color = NexusColors.Text
            )
        }
    }
}

/** 모델 순서 한 줄 — 자기 상태(⋯ 메뉴)만 따로 들고, 1초 시계 대신 '쉬는 중'일 때만 작은 시계를 돌린다. */
@Composable
private fun ChainRow(
    item: ChainItem, idx: Int, total: Int, label: String, hasKey: Boolean, st: ModelStatus?, usage: Int,
    singleMode: Boolean, singleSelected: Boolean, testText: String?,
    onEnabled: (Boolean) -> Unit, onSingle: () -> Unit, onTest: () -> Unit,
    onMove: (Int) -> Unit, onToggleVision: () -> Unit, onRemove: () -> Unit,
    autoOffReason: String? = null,
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (singleMode) {
            RadioButton(selected = singleSelected, onClick = onSingle)
        } else {
            Switch(checked = item.enabled, onCheckedChange = onEnabled)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${idx + 1}. $label", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                if (item.vision) Badge("화면", NexusColors.Violet)
                // 1.0.36 — 분야별 강점 배지 (예: "코딩 특화")
                Badge(ModelSkills.strengthBadge(item.providerId, item.modelId), NexusColors.Cyan)
                if (!hasKey) Badge("키 없음", NexusColors.Red)
                // 1.0.126 — 자동으로 꺼진 모델 옆에 짧은 사유 칩 (스위치를 다시 켜면 사라진다)
                if (!item.enabled && !autoOffReason.isNullOrBlank()) {
                    Badge(ModelAutoOffPolicy.chipLabel(autoOffReason), NexusColors.Amber)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val base = buildString {
                    append(item.modelId)
                    append(" · 오늘 ").append(usage).append("회")
                    if (st != null && st.lastMs > 0) append(" · 최근 ").append("%.1f".format(st.lastMs / 1000.0)).append("초")
                }
                Text(base, fontSize = 12.sp, color = NexusColors.Dim)
                CooldownNote(st)
            }
            if (st != null && st.lastError.isNotBlank()) Text("최근 오류: ${st.lastError.take(140)}", fontSize = 12.sp, color = NexusColors.Amber)
            testText?.let { Text(it, fontSize = 12.sp, color = if (it.startsWith("성공")) NexusColors.Green else NexusColors.Red) }
        }
        Box {
            CircleButton(Glyph.LIST, { menu = true }, size = 36.dp, iconSize = 16.dp, bg = NexusColors.Panel2, fg = NexusColors.Dim)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(18.dp), containerColor = NexusColors.Panel2) {
                DropdownMenuItem(text = { Text("연결 시험") }, enabled = hasKey, onClick = { menu = false; onTest() })
                DropdownMenuItem(text = { Text("위로") }, enabled = idx > 0, onClick = { menu = false; onMove(-1) })
                DropdownMenuItem(text = { Text("아래로") }, enabled = idx < total - 1, onClick = { menu = false; onMove(1) })
                DropdownMenuItem(text = { Text(if (item.vision) "화면 보기 끄기" else "화면 보기 켜기") }, onClick = { menu = false; onToggleVision() })
                DropdownMenuItem(text = { Text("목록에서 빼기", color = NexusColors.Red) }, onClick = { menu = false; onRemove() })
            }
        }
    }
}

/** 쿨다운 중일 때만 0.5초마다 남은 초를 다시 센다 (화면 전체를 1초마다 다시 그리지 않는다). */
@Composable
private fun CooldownNote(st: ModelStatus?) {
    val until = st?.cooldownUntil ?: 0L
    if (until <= 0L) return
    var now by remember(until) { mutableLongStateOf(System.currentTimeMillis()) }
    val left = (until - now + 999) / 1000
    if (left > 0) {
        LaunchedEffect(until) {
            while (System.currentTimeMillis() < until) {
                delay(500)
                now = System.currentTimeMillis()
            }
            now = System.currentTimeMillis()
        }
        Text(" · 쉬는 중 ${left}초", fontSize = 12.sp, color = NexusColors.Dim)
    }
}

private data class SearchKeyRow(val label: String, val keyName: String, val keyUrl: String, val has: Boolean, val masked: String)

/**
 * 1.0.25 — 자료 조사 전용 검색 API 키: Tavily · Serper · SerpApi · Brave Search.
 * 키가 있으면 자료 조사가 Tavily → Serper → SerpApi → Brave 순으로 우선 사용하고, 없으면 무료 검색으로 자동 폴백한다.
 */
@Composable
private fun SearchApiKeysCard(activity: MainActivity) {
    val app = activity.app
    val keyVer by app.secure.version.collectAsState()
    val scope = rememberCoroutineScope()
    var inputs by remember { mutableStateOf(mapOf<String, String>()) }
    val entries: List<SearchKeyRow> = remember(keyVer) {
        listOf(
            SearchKeyRow("Tavily", com.nexus.agent.agent.WebTools.KEY_TAVILY, com.nexus.agent.agent.WebTools.TAVILY_KEY_URL, app.secure.has(com.nexus.agent.agent.WebTools.KEY_TAVILY), app.secure.masked(com.nexus.agent.agent.WebTools.KEY_TAVILY)),
            SearchKeyRow("Serper", com.nexus.agent.agent.WebTools.KEY_SERPER, com.nexus.agent.agent.WebTools.SERPER_KEY_URL, app.secure.has(com.nexus.agent.agent.WebTools.KEY_SERPER), app.secure.masked(com.nexus.agent.agent.WebTools.KEY_SERPER)),
            SearchKeyRow("SerpApi", com.nexus.agent.agent.WebTools.KEY_SERPAPI, com.nexus.agent.agent.WebTools.SERPAPI_KEY_URL, app.secure.has(com.nexus.agent.agent.WebTools.KEY_SERPAPI), app.secure.masked(com.nexus.agent.agent.WebTools.KEY_SERPAPI)),
            SearchKeyRow("Brave Search", com.nexus.agent.agent.WebTools.KEY_BRAVE, com.nexus.agent.agent.WebTools.BRAVE_KEY_URL, app.secure.has(com.nexus.agent.agent.WebTools.KEY_BRAVE), app.secure.masked(com.nexus.agent.agent.WebTools.KEY_BRAVE)),
            SearchKeyRow("Naver API HUB Client ID", com.nexus.agent.agent.WebTools.KEY_NAVER_ID, com.nexus.agent.agent.WebTools.NAVER_KEY_URL, app.secure.has(com.nexus.agent.agent.WebTools.KEY_NAVER_ID), app.secure.masked(com.nexus.agent.agent.WebTools.KEY_NAVER_ID)),
            SearchKeyRow("Naver API HUB Client Secret", com.nexus.agent.agent.WebTools.KEY_NAVER_SECRET, com.nexus.agent.agent.WebTools.NAVER_KEY_URL, app.secure.has(com.nexus.agent.agent.WebTools.KEY_NAVER_SECRET), app.secure.masked(com.nexus.agent.agent.WebTools.KEY_NAVER_SECRET)),
        )
    }
    SectionCard(
        "검색 전용 API 키 (자료 조사 강화)",
        "한국어 질의엔 네이버 검색 API(NAVER API HUB Client ID + Client Secret 둘 다)를 먼저 쓰고, 결과가 부족하면 Tavily → Serper → SerpApi → Brave 로 보강해요. 하나도 없으면 무료 검색으로 자동 폴백. 네이버 키 발급: ${com.nexus.agent.agent.WebTools.NAVER_KEY_GUIDE} (구 developers.naver.com 키도 401/403 시 자동 폴백) · Tavily(app.tavily.com · 월 1,000회) · Serper(serper.dev) · SerpApi(serpapi.com) · Brave(월 2,000회).",
    ) {
        entries.forEachIndexed { idx, row ->
            val label = row.label
            val keyName = row.keyName
            val keyUrl = row.keyUrl
            val has = row.has
            val masked = row.masked
            val input = inputs[keyName].orEmpty()
            if (idx > 0) Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (has && masked.isNotBlank()) Badge("$label 저장됨 $masked", NexusColors.Green) else Badge("$label 없음", NexusColors.Dim)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input, onValueChange = { inputs = inputs + (keyName to it) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    placeholder = { Text(if (has) "새 $label 키로 바꾸려면 입력" else "$label API 키 붙여넣기") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Spacer(Modifier.width(8.dp))
                Button(enabled = input.isNotBlank(), onClick = {
                    val v = input.trim()
                    scope.launch {
                        withContext(Dispatchers.IO) { app.secure.put(keyName, v) } // 키 암호화는 IO 스레드에서 — 클릭 렉 방지
                        inputs = inputs - keyName
                        activity.toast("$label 키 저장했어요")
                    }
                }) { Text("저장") }
                if (has) {
                    TextButton(onClick = {
                        DeleteGuard.ask("${label} 키를 삭제할까요?", "저장된 ${label} API 키가 삭제돼요.") {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.secure.put(keyName, null) }
                                activity.toast("$label 키 삭제했어요")
                            }
                        }
                    }) { Text("삭제", color = NexusColors.Red) }
                }
            }
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(keyUrl))) } }) {
                Text("$label 키 발급 페이지 열기")
            }
        }
    }
}

@Composable
private fun ProviderCard(activity: MainActivity, p: Provider, onPick: () -> Unit, onAddManual: (String) -> Unit) {
    val app = activity.app
    val keyVer by app.secure.version.collectAsState()
    val ver by app.settings.version.collectAsState()
    val provChain = remember(ver, p.id) { app.settings.chain.filter { it.providerId == p.id } }
    var keyInput by remember(p.id) { mutableStateOf("") }
    var manual by remember(p.id) { mutableStateOf("") }
    // 1.0.19 — 키 복호화(Keystore)·보유 확인은 keyVer 가 바뀔 때만 한 번 한다 (예전엔 재그리기마다 호출)
    val hasKey = remember(keyVer, p.id) { app.catalog.hasKey(p) }
    val hasSaved = remember(keyVer, p.id) { app.secure.has("key_${p.id}") }
    val masked = remember(keyVer, p.id) { app.secure.masked("key_${p.id}") }
    val scope = rememberCoroutineScope()

    SectionCard(p.name + if (p.custom) " (직접 추가)" else "", p.freeNote) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasKey && masked.isNotBlank()) Badge("키 저장됨 $masked", NexusColors.Green)
            else if (p.needsKey) Badge("키 없음", NexusColors.Red)
            else Badge("키 없이 사용 가능", NexusColors.Green)
            Text(p.baseUrl, fontSize = 11.sp, color = NexusColors.Dim)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = keyInput, onValueChange = { keyInput = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(if (hasKey) "새 키로 바꾸려면 입력" else "API 키 붙여넣기") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Spacer(Modifier.width(8.dp))
            Button(enabled = keyInput.isNotBlank(), onClick = {
                val v = keyInput.trim()
                scope.launch {
                    // 1.0.25 — Keystore 암호화는 IO 스레드로 옮겨 버튼 클릭 렉 제거
                    withContext(Dispatchers.IO) { app.catalog.setKey(p.id, v) }
                    keyInput = ""; app.router.resetCooldowns(); activity.toast("${p.name} 키 저장")
                }
            }) { Text("저장") }
            if (hasSaved) {
                TextButton(onClick = {
                    DeleteGuard.ask("${p.name} 키를 삭제할까요?", "저장된 ${p.name} API 키가 삭제돼요.") {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.catalog.setKey(p.id, null) }
                            activity.toast("${p.name} 키 삭제했어요")
                        }
                    }
                }) { Text("삭제", color = NexusColors.Red) }
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (p.keyUrl.isNotBlank()) OutlinedButton(onClick = {
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl))) }
            }) { Text("키 발급 페이지 열기") }
            OutlinedButton(onClick = onPick) { Text("모델 목록 보기 (기본 ${p.defaultModels.size}개)") }
            // 1.0.47 — 이 제공업체의 모델을 한 번에 모두 선택/해제
            if (provChain.isNotEmpty()) {
                OutlinedButton(onClick = {
                    app.settings.chain = ChainBulk.setProvider(app.settings.chain, p.id, !ChainBulk.allEnabled(provChain))
                }) { Text("${ChainBulk.label(provChain)} (${provChain.count { it.enabled }}/${provChain.size})", fontSize = 12.5.sp) }
            }
            if (p.custom) TextButton(onClick = {
                app.settings.customProviders = app.settings.customProviders.filterNot { it.id == p.id }
                app.settings.chain = app.settings.chain.filterNot { it.providerId == p.id }
            }) { Text("이 제공업체 삭제", color = NexusColors.Red) }
        }
        if (p.id == "cloudflare") {
            var accountId by remember(keyVer) { mutableStateOf(app.catalog.accountId()) }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = accountId, onValueChange = { accountId = it },
                    modifier = Modifier.weight(1f), singleLine = true,
                    placeholder = { Text("Cloudflare 계정 ID (32자리)") },
                )
                Spacer(Modifier.width(8.dp))
                Button(enabled = accountId.isNotBlank(), onClick = {
                    app.catalog.setAccountId(accountId.trim()); activity.toast("Cloudflare 계정 ID 저장")
                }) { Text("저장") }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = manual, onValueChange = { manual = it }, singleLine = true,
                modifier = Modifier.weight(1f),
                placeholder = { Text("모델 ID 직접 입력 (예: ${p.defaultModels.firstOrNull()?.id ?: "model-name"})") },
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(enabled = manual.isNotBlank(), onClick = { onAddManual(manual.trim()); manual = "" }) { Text("순서에 추가") }
        }
    }
}

/**
 * 1.0.40 — 온디바이스 로컬 AI 카드.
 *  - 기기 안의 .task/.litertlm/.bin 모델을 [파일 선택](SAF)으로 가져오거나 추천 모델을 원클릭 다운로드
 *  - 다운로드 진행률 % 바 · [취소] · [삭제]
 *  - 고른 모델은 [저장]을 눌러야 settings.localModelPath/localModelName 과 모델 순서(체인)에 반영된다
 */
@Composable
private fun LocalOnDeviceCard(activity: MainActivity) {
    val app = activity.app
    val scope = rememberCoroutineScope()
    val ver by app.settings.version.collectAsState()
    val modelVer by app.localModels.version.collectAsState()
    val dl by app.localModels.download.collectAsState()

    val savedPath = remember(ver) { app.settings.localModelPath }
    val savedName = remember(ver) { app.settings.localModelName }
    // 1.0.42 — 모델 파일 스캔(디스크 I/O)은 IO 스레드에서 하고, 결과만 상태로 받아 UI 프레임을 막지 않는다
    var installed by remember { mutableStateOf<List<File>>(emptyList()) }
    LaunchedEffect(modelVer, ver) {
        installed = withContext(Dispatchers.IO) { runCatching { app.localModels.installedFiles() }.getOrDefault(emptyList()) }
    }
    val installedNames = remember(installed) { installed.map { it.name }.toSet() }
    var selectedPath by remember(savedPath, modelVer) { mutableStateOf(savedPath) }
    var selectedName by remember(savedName, modelVer) { mutableStateOf(savedName) }
    var saveFlash by remember { mutableStateOf(false) }
    LaunchedEffect(saveFlash) {
        if (saveFlash) { delay(2600); saveFlash = false }
    }

    // [파일 선택] — SAF 로 기기 어디서든 모델 파일을 골라 앱 내부 local_models/ 로 복사한다
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                activity.toast("파일을 복사하는 중…")
                val f = app.localModels.importFromUri(uri)
                if (f != null) {
                    selectedPath = f.absolutePath
                    selectedName = app.localModels.labelFor(f)
                    activity.toast("모델 파일을 불러왔어요. [저장]을 눌러 적용하세요.")
                } else {
                    activity.toast("불러오지 못했어요. .task / .litertlm / .bin 파일인지, 크기가 1MB 이상인지 확인하세요.")
                }
            }
        }
    }

    // 이 화면에서 지켜보다 다운로드가 막 끝났을 때만 자동으로 그 모델을 선택해 [저장]만 누르면 되게 한다
    // (화면을 나갔다 들어왔을 때 예전 완료 상태로 선택을 덮어쓰지 않도록 진행 중이었던 presetId 를 기억한다)
    var sawRunningFor by remember { mutableStateOf("") }
    LaunchedEffect(dl?.running, dl?.status) {
        val d = dl ?: return@LaunchedEffect
        if (d.running) sawRunningFor = d.presetId
        if (d.status == LocalModelStore.STATUS_DONE && sawRunningFor == d.presetId) {
            sawRunningFor = ""
            val p = LocalModelStore.presetById(d.presetId)
            if (p != null) {
                val f = File(app.localModels.dir, p.fileName)
                if (f.exists()) {
                    selectedPath = f.absolutePath
                    selectedName = p.label
                    activity.toast("${p.label} 다운로드 완료 — [저장]을 눌러 적용하세요.")
                }
            }
        }
    }

    SectionCard(
        "온디바이스 로컬 AI",
        "인터넷·API 키 없이 태블릿 안에서만 모델을 실행합니다(100% 오프라인). MediaPipe LLM Inference용 .task(또는 .litertlm/.bin) 모델을 씁니다. 큰 모델일수록 RAM·저장공간을 많이 쓰고 첫 응답이 느립니다.",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                savedPath.isNotBlank() && File(savedPath).exists() -> Badge("현재: $savedName · 저장됨", NexusColors.Green)
                installed.isNotEmpty() -> Badge("설치된 모델 ${installed.size}개 · 아직 저장 안 됨", NexusColors.Amber)
                else -> Badge("모델 미설치", NexusColors.Dim)
            }
            if (saveFlash) Badge("저장됐어요", NexusColors.Green)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaudeButton("파일 선택", { picker.launch(arrayOf("*/*")) }, glyph = Glyph.ATTACH, compact = true)
            ClaudeButton("저장", {
                if (selectedPath.isNotBlank()) {
                    val f = File(selectedPath)
                    val name = selectedName.ifBlank { f.name }
                    app.settings.localModelPath = f.absolutePath
                    app.settings.localModelName = name
                    LocalModelStore.registerChainModel(app.settings, f.name)
                    app.router.resetCooldowns()
                    saveFlash = true
                    activity.toast("저장됐어요")
                }
            }, enabled = selectedPath.isNotBlank(), primary = true, glyph = Glyph.CHECK, compact = true)
            Text(
                "선택: ${if (selectedPath.isBlank()) "없음" else selectedName.ifBlank { File(selectedPath).name }}",
                fontSize = 12.sp, color = if (selectedPath.isBlank()) NexusColors.Dim else NexusColors.Cyan, maxLines = 1,
            )
        }

        Spacer(Modifier.height(10.dp))
        Text("추천 경량 모델 (원클릭 다운로드)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text)
        Spacer(Modifier.height(4.dp))
        LocalModelStore.CATALOG.forEach { p ->
            key(p.id) {
                val target = File(app.localModels.dir, p.fileName)
                val isInstalled = p.fileName in installedNames
                val active = dl?.presetId == p.id
                Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(p.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text, modifier = Modifier.weight(1f, fill = false))
                        if (p.recommended) Badge("추천", NexusColors.Cyan)
                        if (isInstalled) Badge("다운로드됨", NexusColors.Green)
                    }
                    Text(p.note, fontSize = 11.5.sp, color = NexusColors.Dim, lineHeight = 16.sp)
                    Spacer(Modifier.height(3.dp))
                    if (p.gated || p.url.isBlank()) {
                        OutlinedButton(onClick = {
                            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.pageUrl))) }
                        }) { Text("공식 페이지 열기 (로그인 후 다운로드 → 파일 선택)") }
                    } else if (active && dl?.running == true) {
                        val d = dl!!
                        val frac = d.percent / 100f
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(6.dp))
                        Spacer(Modifier.height(3.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${d.percent}% · ${LocalModelStore.formatMb(d.bytes)} / ${LocalModelStore.formatMb(d.total)}", fontSize = 12.sp, color = NexusColors.Cyan)
                            ClaudeButton("취소", { app.localModels.cancelDownload() }, compact = true, glyph = Glyph.CLOSE)
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ClaudeButton(if (isInstalled) "다시 받기" else "다운로드", {
                                scope.launch { app.localModels.download(p) }
                            }, glyph = Glyph.DOWNLOAD, compact = true)
                            if (isInstalled) {
                                ClaudeButton("선택", {
                                    selectedPath = target.absolutePath
                                    selectedName = p.label
                                }, compact = true)
                                ClaudeButton("삭제", {
                                    DeleteGuard.ask("로컬 AI 모델 파일을 삭제할까요?", "‘${p.label}’ 모델 파일이 기기에서 삭제돼요.") {
                                        scope.launch {
                                            withContext(Dispatchers.IO) { app.localModels.delete(p.fileName, app.settings) }
                                            if (selectedPath == target.absolutePath) { selectedPath = ""; selectedName = "" }
                                            activity.toast("삭제했어요")
                                        }
                                    }
                                }, compact = true)
                            }
                        }
                        if (active && dl?.status == LocalModelStore.STATUS_ERROR) {
                            Text("다운로드 실패: ${dl?.error.orEmpty()}", fontSize = 12.sp, color = NexusColors.Red, lineHeight = 16.sp)
                        } else if (active && dl?.status == LocalModelStore.STATUS_CANCELLED) {
                            Text("다운로드를 취소했어요.", fontSize = 12.sp, color = NexusColors.Amber)
                        }
                    }
                }
                HorizontalDivider(color = NexusColors.Line)
            }
        }

        if (installed.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("내 기기에 있는 모델", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.Text)
            installed.forEach { f ->
                key(f.absolutePath) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(app.localModels.labelFor(f), fontSize = 13.sp, color = NexusColors.Text, maxLines = 1)
                            Text("${f.name} · ${LocalModelStore.formatMb(f.length())}", fontSize = 11.5.sp, color = NexusColors.Dim, maxLines = 1)
                        }
                        ClaudeButton("사용", {
                            selectedPath = f.absolutePath
                            selectedName = app.localModels.labelFor(f)
                        }, compact = true, primary = selectedPath == f.absolutePath)
                        ClaudeButton("삭제", {
                            DeleteGuard.ask("로컬 AI 모델 파일을 삭제할까요?", "‘${f.name}’ 모델 파일이 기기에서 삭제돼요.") {
                                scope.launch {
                                    withContext(Dispatchers.IO) { app.localModels.delete(f.name, app.settings) }
                                    if (selectedPath == f.absolutePath) { selectedPath = ""; selectedName = "" }
                                    activity.toast("삭제했어요")
                                }
                            }
                        }, compact = true)
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "모델은 앱 내부 저장소(filesDir/local_models)에만 저장되고 바깥으로 나가지 않습니다. [저장]을 누르면 AI 엔진의 모델 순서에 '온디바이스 로컬 AI'가 추가됩니다 (자동 모드에서는 다른 모델이 실패할 때 이어서 시도하고, '모델 하나만'에서 고르면 로컬만 사용합니다).",
            fontSize = 11.5.sp, color = NexusColors.Dim, lineHeight = 16.sp,
        )
    }
}

/**
 * 1.0.40 — PC 로컬 AI (Ollama · LM Studio) 원터치 연동 카드.
 * 프리셋 칩 → IP/주소 입력 → [연결 테스트 & 모델 불러오기](/v1/models 조회해 모델 자동 등록) → [저장] → 완료 배지.
 */
@Composable
private fun PcLocalAiCard(activity: MainActivity) {
    val app = activity.app
    val scope = rememberCoroutineScope()
    val ver by app.settings.version.collectAsState()
    var preset by remember { mutableStateOf(LocalAiPresets.OLLAMA) }
    var address by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var fetched by remember { mutableStateOf<List<String>>(emptyList()) }
    var saveFlash by remember { mutableStateOf(false) }
    LaunchedEffect(saveFlash) {
        if (saveFlash) { delay(2600); saveFlash = false }
    }
    val baseUrl = LocalAiPresets.resolveBaseUrl(address, preset)
    val savedProvider = remember(ver, baseUrl) { app.settings.customProviders.firstOrNull { it.baseUrl == baseUrl } }
    val savedChainCount = remember(ver, savedProvider?.id) {
        val pid = savedProvider?.id ?: return@remember 0
        app.settings.chain.count { it.providerId == pid }
    }

    fun register(base: String, ids: List<String>) {
        if (base.isBlank()) return
        val id = LocalAiPresets.providerIdFor(base)
        val name = LocalAiPresets.displayName(preset, base)
        val cur = app.settings.customProviders
        val cp = CustomProvider(id, name, base)
        app.settings.customProviders = if (cur.any { it.id == id }) cur.map { if (it.id == id) cp else it } else cur + cp
        var chain = app.settings.chain
        ids.forEach { mid ->
            if (chain.none { it.providerId == id && it.modelId == mid }) chain = chain + ChainItem(id, mid, Providers.guessVision(id, mid))
        }
        app.settings.chain = chain
        app.router.resetCooldowns()
    }

    SectionCard(
        "PC 로컬 AI (Ollama · LM Studio)",
        "같은 Wi‑Fi 에 있는 PC 의 로컬 AI 서버를 원터치로 연결합니다. 프리셋을 고르고 PC 주소를 넣은 뒤 [연결 테스트 & 모델 불러오기] → 모델 자동 등록 → [저장]. API 키는 필요 없습니다.",
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LocalAiPresets.presets.forEach { pr ->
                FilterChip(
                    selected = preset == pr.id,
                    onClick = { preset = pr.id; status = ""; statusOk = false; fetched = emptyList(); saveFlash = false },
                    label = { Text(pr.label) },
                )
            }
            FilterChip(
                selected = preset == LocalAiPresets.CUSTOM,
                onClick = { preset = LocalAiPresets.CUSTOM; status = ""; statusOk = false; fetched = emptyList(); saveFlash = false },
                label = { Text("직접 입력") },
            )
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = address,
            onValueChange = { address = it; status = ""; statusOk = false; saveFlash = false },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(if (preset == LocalAiPresets.CUSTOM) "http://192.168.0.10:8000/v1" else "PC IP 주소 (예: 192.168.0.10) — 포트는 자동") },
        )
        if (baseUrl.isNotBlank()) Text("주소: $baseUrl", fontSize = 12.sp, color = NexusColors.Cyan)
        Text(LocalAiPresets.hintFor(preset), fontSize = 11.5.sp, color = NexusColors.Dim, lineHeight = 16.sp)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaudeButton("연결 테스트 & 모델 불러오기", {
                val base = LocalAiPresets.resolveBaseUrl(address, preset)
                if (base.isNotBlank()) {
                    loading = true; status = "연결 확인 중…"; statusOk = false; fetched = emptyList(); saveFlash = false
                    scope.launch {
                        try {
                            val ids = LocalAiPresets.fetchModels(app.http, base)
                            fetched = ids
                            register(base, ids) // 조회한 모델을 바로 모델 순서에 자동 등록
                            statusOk = true
                            status = "연결 성공 · 모델 ${ids.size}개 자동 등록됨: ${ids.take(5).joinToString(", ")}${if (ids.size > 5) " …" else ""} — [저장]을 눌러 주세요"
                        } catch (e: Exception) {
                            statusOk = false
                            status = LocalAiPresets.failureHint(preset) + " (${e.message ?: e.javaClass.simpleName})"
                        } finally {
                            loading = false
                        }
                    }
                }
            }, enabled = address.isNotBlank() && !loading, primary = true, glyph = Glyph.REFRESH, compact = true)
            if (loading) CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
            ClaudeButton("저장", {
                val base = LocalAiPresets.resolveBaseUrl(address, preset)
                if (base.isNotBlank()) {
                    register(base, fetched)
                    saveFlash = true
                    activity.toast("저장됐어요")
                }
            }, enabled = address.isNotBlank(), glyph = Glyph.CHECK, compact = true)
            if (saveFlash) Badge("저장됐어요", NexusColors.Green)
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(status, fontSize = 12.sp, color = if (statusOk) NexusColors.Green else NexusColors.Amber, lineHeight = 16.sp)
        }
        if (savedProvider != null) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Badge("연결됨 · ${savedProvider.name} · 모델 ${savedChainCount}개", NexusColors.Green)
                Text(savedProvider.baseUrl, fontSize = 11.5.sp, color = NexusColors.Dim)
            }
        }
    }
}

@Composable
private fun CustomProviderCard(activity: MainActivity) {
    val app = activity.app
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    SectionCard(
        "OpenAI 호환 제공업체 직접 추가",
        "Cloudflare Workers AI, Together, 로컬 PC 의 Ollama·LM Studio 등 /v1/chat/completions 형식이면 모두 연결됩니다. 예) http://192.168.0.10:11434/v1"
    ) {
        OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), placeholder = { Text("이름 (예: 내 PC Ollama)") })
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), placeholder = { Text("기본 주소 (…/v1 까지)") })
        Spacer(Modifier.height(6.dp))
        Button(enabled = name.isNotBlank() && url.trim().startsWith("http"), onClick = {
            val id = "custom_" + System.currentTimeMillis()
            app.settings.customProviders = app.settings.customProviders + CustomProvider(id, name.trim(), url.trim().trimEnd('/'))
            name = ""; url = ""
            activity.toast("추가됨. 아래로 내려 키(필요하면)와 모델을 넣으세요.")
        }) { Text("추가") }
    }
}

@Composable
private fun ModelPickerDialog(activity: MainActivity, p: Provider, onDismiss: () -> Unit, onAdd: (ModelInfo) -> Unit) {
    val app = activity.app
    val scope = rememberCoroutineScope()
    var models by remember(p.id) { mutableStateOf(app.catalog.models(p.id)) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var freeOnly by remember { mutableStateOf(p.id == "openrouter") }
    var visionOnly by remember { mutableStateOf(false) }
    var chainTick by remember { mutableStateOf(0) }
    val hasKey = remember(p.id) { app.catalog.hasKey(p) }
    val chosen = remember(chainTick, models, p.id) {
        app.settings.chain.filter { it.providerId == p.id }.map { it.modelId }.toSet()
    }

    fun refresh() {
        loading = true; error = ""
        scope.launch {
            try {
                models = app.catalog.refresh(p.id)
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(p.id) {
        if (app.catalog.catalogFetchedAt(p.id) == 0L && hasKey) refresh()
    }

    // 검색어·필터가 바뀔 때만 거른다 (재그리기마다 266종 전체를 다시 filter 하지 않는다)
    val shown = remember(models, query, freeOnly, visionOnly) {
        models.filter {
            (query.isBlank() || it.id.contains(query, true) || it.label.contains(query, true)) &&
                (!freeOnly || it.free != false) && (!visionOnly || it.vision)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
        dismissButton = { TextButton(enabled = !loading, onClick = { refresh() }) { Text("새로 불러오기") } },
        title = { Text("${p.name} 모델 (${shown.size}/${models.size})") },
        text = {
            Column {
                if (!hasKey) Text("키를 먼저 저장해야 최신 목록을 불러올 수 있습니다. 지금은 기본 목록입니다.", color = NexusColors.Amber, fontSize = 13.sp)
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), placeholder = { Text("검색 (예: flash, llama, qwen)") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = freeOnly, onCheckedChange = { freeOnly = it }); Text("무료만", fontSize = 13.sp)
                    Spacer(Modifier.width(12.dp))
                    Checkbox(checked = visionOnly, onCheckedChange = { visionOnly = it }); Text("비전만", fontSize = 13.sp)
                    if (loading) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp) }
                }
                if (error.isNotBlank()) Text("불러오기 실패: $error", color = NexusColors.Red, fontSize = 13.sp)
                // 1.0.47 — 보이는 모델을 한 번에 모두 선택(모델 순서에 추가)/해제
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("순서에 담김 ${shown.count { it.id in chosen }}/${shown.size}", fontSize = 12.sp, color = NexusColors.Dim, modifier = Modifier.weight(1f))
                    OutlinedButton(
                        onClick = {
                            app.settings.chain = ChainBulk.addMissing(app.settings.chain, p.id, shown)
                            chainTick++; activity.toast("보이는 모델 ${shown.size}개를 모두 선택했어요")
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("모두 선택", fontSize = 12.sp) }
                    OutlinedButton(
                        enabled = shown.any { it.id in chosen },
                        onClick = {
                            app.settings.chain = ChainBulk.removeModels(app.settings.chain, p.id, shown)
                            chainTick++; activity.toast("보이는 모델을 모두 해제했어요")
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("모두 해제", fontSize = 12.sp) }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(shown, key = { it.id }, contentType = { "model-pick" }) { m ->
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { onAdd(m) }.noxGlassSurface(RoundedCornerShape(12.dp), liteInScroll = true)
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(m.label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                                    if (m.free == true) Badge("무료", NexusColors.Green)
                                    if (m.vision) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                        GlyphIcon(Glyph.CAMERA, NexusColors.Violet, size = 12.dp)
                                        Badge("비전", NexusColors.Violet)
                                    }
                                    if (m.context > 0) Badge("${m.context / 1000}K", NexusColors.Dim)
                                }
                                Text(m.id, fontSize = 12.sp, color = NexusColors.Dim)
                                if (m.note.isNotBlank()) Text(m.note, fontSize = 11.sp, color = NexusColors.Dim, maxLines = 2)
                                Text(
                                    if (m.id in chosen) "선택됨 — 모델 순서에서 빼려면 모두 해제" else "눌러서 모델 순서에 추가",
                                    fontSize = 11.sp, color = if (m.id in chosen) NexusColors.Green else NexusColors.Cyan,
                                )
                            }
                        }
                    }
                }
            }
        }
    )
}
