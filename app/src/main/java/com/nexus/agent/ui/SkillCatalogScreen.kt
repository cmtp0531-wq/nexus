package com.nexus.agent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.SkillCategory
import com.nexus.agent.agent.SkillRegistry
import com.nexus.agent.agent.SkillRouter
import com.nexus.agent.agent.SkillRuntime
import com.nexus.agent.agent.SkillSpec

/**
 * 1.0.76 — 스킬 카탈로그 브라우저 (#109).
 * 10개 영역 110+ 스킬을 카테고리·검색으로 탐색하고, 예시 프롬프트로 바로 실행하거나 복사한다.
 */
@Composable
fun SkillCatalogScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val context = LocalContext.current
    val all = remember { SkillRegistry.all }
    val validation = remember { SkillRegistry.validate() }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<SkillCategory?>(null) }

    val shown = remember(query, category) {
        val q = query.trim().lowercase()
        all.filter { s ->
            (category == null || s.category == category) &&
                (q.isEmpty() || s.name.lowercase().contains(q) || s.summary.lowercase().contains(q) ||
                    s.id.contains(q) || s.keywords.any { it.contains(q) } || s.tools.any { it.lowercase().contains(q) } || s.no.toString() == q)
        }
    }

    Column(Modifier.fillMaxSize().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("스킬 카탈로그", color = NexusColors.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Text("${all.size}개 · ${SkillCategory.entries.size}개 영역", color = NexusColors.Mist, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            if (!validation.ok) Text("검증 문제 ${validation.problems.size}", color = NexusColors.Red, fontSize = 11.sp)
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(60) },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("스킬 검색 (이름 · 키워드 · 도구 · 번호)", fontSize = 12.5.sp) },
            textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
            shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SlimChip("전체 ${all.size}", category == null) { category = null }
            SkillCategory.entries.forEach { c ->
                SlimChip("${c.label} ${SkillRegistry.byCategory(c).size}", category == c) { category = c }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (shown.isEmpty()) {
            EmptyHint(Glyph.SEARCH, "검색 결과가 없어요", "다른 키워드나 번호로 찾아보세요.")
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { skill -> SkillCard(skill, context, onRun = {
                    activity.app.agent.submit(SkillRouter.runPrompt(skill))
                    activity.toast("#${skill.no} ${skill.name} 실행")
                    go(Screen.HOME)
                }) }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun SkillCard(skill: SkillSpec, context: Context, onRun: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(NexusColors.Panel).border(0.6.dp, NexusColors.Hairline, shape).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).background(NexusColors.Mist.copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 2.dp)
            ) { Text("#${skill.no}", color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(8.dp))
            Text(skill.name, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(skill.category.label, color = NexusColors.Faint, fontSize = 10.sp)
        }
        Spacer(Modifier.height(4.dp))
        SelectionContainer {
            Text(skill.summary, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.height(5.dp))
        Text("도구: " + skill.tools.joinToString(" · "), color = NexusColors.Faint, fontSize = 10.5.sp)
        Spacer(Modifier.height(3.dp))
        Text("예: " + skill.example, color = NexusColors.Mist.copy(alpha = 0.86f), fontSize = 11.5.sp)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaudeButton("예시로 실행", onRun, primary = true, compact = true, glyph = Glyph.BOLT)
            ClaudeButton("복사", {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("NOX 스킬", SkillRouter.runPrompt(skill)))
            }, compact = true, glyph = Glyph.COPY)
            Spacer(Modifier.weight(1f))
            val direct = SkillRuntime.runDirect(skill.id, skill.example)
            if (direct != null) Text("앱 내 계산", color = NexusColors.Green, fontSize = 10.sp, fontWeight = FontWeight.Medium)
            else Text(skill.id, color = NexusColors.Faint, fontSize = 9.5.sp)
        }
    }
}
