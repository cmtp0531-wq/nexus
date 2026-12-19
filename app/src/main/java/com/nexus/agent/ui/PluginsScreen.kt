package com.nexus.agent.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.data.PluginDef
import com.nexus.agent.data.PluginGroup
import com.nexus.agent.data.PluginRegistry

/** 1.0.23 — 플러그인 허브: 기본(키 불필요) + 확장(키 연결 시 활성화) 플러그인을 한 화면에서 켜고 끈다 */
@Composable
fun PluginsScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val states by app.plugins.states.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val onCount = remember(states, keyVer) {
        PluginRegistry.all.count { PluginRegistry.isUsable(it, states) { n -> app.secure.has(n) } }
    }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "플러그인",
            "피클 기본 능력과 유용한 도구를 한곳에서 켜고 꺼요. 켜 둔 플러그인은 채팅·에이전트가 자동으로 불러 써요.",
            trailing = { Badge("$onCount/${PluginRegistry.all.size} 사용 중", NexusColors.Mist) },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            PluginGroup.values().forEach { group ->
                item(key = "header-${group.name}") {
                    SectionLabel(group.label, Modifier.padding(top = 4.dp, bottom = 0.dp))
                }
                items(PluginRegistry.all.filter { it.group == group }, key = { it.id }) { def ->
                    PluginCard(activity, def, go)
                }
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
    val enabled = states[def.id] ?: def.defaultOn
    val hasKey = remember(keyVer, def.id) { def.keyName?.let { app.secure.has(it) } ?: true }
    val masked = remember(keyVer, def.id) { def.keyName?.let { app.secure.masked(it) }.orEmpty() }
    var keyInput by remember(def.id) { mutableStateOf("") }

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
                    val kn = def.keyName
                    if (kn != null) {
                        if (hasKey) Badge(if (def.id == "github") "토큰 연결됨" else "연결됨", NexusColors.Mist)
                        else Badge(if (def.keyRequired) "키 필요" else "토큰 선택", NexusColors.Faint)
                    }
                }
                Text(def.description, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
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
                        if (hasKey) "Agnes 키 연결됨 ($masked)" else "Agnes 키를 설정 → API 키의 Agnes 칸에서 연결해요",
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
                        placeholder = { Text(def.keyHint, fontSize = 11.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text, fontSize = 12.sp),
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.width(6.dp))
                    ClaudeButton("저장", {
                        val v = keyInput.trim()
                        if (v.isNotBlank()) {
                            app.secure.put(kn, v); keyInput = ""
                            activity.toast("${def.keyLabel} 저장했어요")
                        }
                    }, compact = true, primary = true, enabled = keyInput.isNotBlank())
                    if (hasKey) {
                        Spacer(Modifier.width(4.dp))
                        ClaudeButton("삭제", { app.secure.put(kn, null); activity.toast("${def.keyLabel} 삭제했어요") }, compact = true)
                    }
                }
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasKey && masked.isNotBlank()) Text("저장됨 $masked", color = NexusColors.Faint, fontSize = 11.sp)
                    if (def.keyUrl.isNotBlank()) {
                        ClaudeButton("발급 페이지 열기", {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(def.keyUrl))) }
                        }, compact = true, glyph = Glyph.LINK)
                    }
                }
            }
        }

        // 기기 권한이 필요한 플러그인은 바로 권한을 요청할 수 있게 한다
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
