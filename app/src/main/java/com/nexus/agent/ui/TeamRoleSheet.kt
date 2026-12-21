package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamRole

/**
 * 1.0.45 — 자유 자동화 역할 관리 시트.
 * 역할 추가 · 편집(이름 · 성향/지시 프롬프트 · 전담 AI 모델) · 삭제를 할 수 있다.
 * 바꿀 때마다 바로 Settings.freeTeamRolesJson 과 열린 FREE 세션에 저장된다.
 */
@Composable
internal fun RoleManagerSheet(
    roles: List<TeamRole>,
    modelOptions: List<Pair<String, String>>,
    enabled: Boolean,
    onPersist: (List<TeamRole>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var local by remember(roles) { mutableStateOf(roles) }
    var formOpen by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var persona by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var modelMenu by remember { mutableStateOf(false) }

    fun openForm(role: TeamRole?) {
        editingId = role?.id
        name = role?.name.orEmpty()
        persona = role?.persona.orEmpty()
        model = role?.preferredModel.orEmpty()
        formOpen = true
    }

    fun saveForm() {
        val n = name.trim().take(TeamFlow.MAX_ROLE_NAME)
        if (n.isEmpty()) return
        val p = persona.trim().take(TeamFlow.MAX_ROLE_PERSONA)
        val id = editingId
        val next = if (id == null) {
            val created = TeamFlow.newCustomRole(n, p, model, local) ?: return
            local + created
        } else {
            local.map { r ->
                if (r.id != id) r else r.copy(
                    name = n,
                    persona = p,
                    preferredModel = model,
                    kind = TeamFlow.inferRoleKind(n, p),
                    duty = p.take(220).ifBlank { r.duty },
                    custom = true,
                )
            }
        }
        local = TeamFlow.normalizeFreeRoles(next)
        onPersist(local)
        formOpen = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = NexusColors.Panel,
        contentColor = NexusColors.Text,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = NexusColors.Line) },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            if (!formOpen) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("자유 자동화 역할", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
                        Text("정해진 순서 없이 사람 단톡방처럼 끼어드는 AI 역할을 만들고 바꿔요. (최대 ${TeamFlow.MAX_FREE_ROLES}명)", color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp)
                    }
                    Text("완료", color = NexusColors.Mist, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick { onDismiss() }.padding(horizontal = 8.dp, vertical = 6.dp))
                }
                Spacer(Modifier.height(10.dp))
                local.forEach { r ->
                    val color = roleColor(r.kind)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp)).background(NexusColors.Panel2)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                            GlyphIcon(roleGlyph(r.kind), color, size = 13.dp)
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(r.name, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                Spacer(Modifier.width(5.dp))
                                Badge(r.kind.label, color)
                            }
                            Text(
                                r.persona.ifBlank { r.duty },
                                color = NexusColors.Dim, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            val ml = modelOptions.firstOrNull { it.first == r.preferredModel }?.second ?: r.preferredModel
                            if (ml.isNotBlank()) Text("전담 AI · $ml", color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.size(30.dp).clip(CircleShape).bouncyClick(enabled = enabled) { openForm(r) }, contentAlignment = Alignment.Center) {
                            GlyphIcon(Glyph.PENCIL, NexusColors.Dim, size = 13.dp)
                        }
                        Box(
                            Modifier.size(30.dp).clip(CircleShape).bouncyClick(enabled = enabled && local.size > 1) {
                                if (local.size > 1) {
                                    local = local.filterNot { it.id == r.id }
                                    onPersist(local)
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            GlyphIcon(Glyph.TRASH, if (local.size > 1) NexusColors.Faint else NexusColors.Line, size = 13.dp)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (local.size < TeamFlow.MAX_FREE_ROLES) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick(enabled = enabled) { openForm(null) }
                            .padding(horizontal = 10.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlyphIcon(Glyph.PLUS, NexusColors.Mist, size = 16.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("역할 추가", color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (editingId == null) "새 역할 만들기" else "역할 편집",
                        color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Text("목록", color = NexusColors.Dim, fontSize = 12.5.sp, modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick { formOpen = false }.padding(horizontal = 8.dp, vertical = 6.dp))
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(TeamFlow.MAX_ROLE_NAME) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("역할 이름", fontSize = 12.sp) },
                    placeholder = { Text("예: UX 디자이너 · 수학 선생님 · 마케터", fontSize = 12.5.sp) },
                    textStyle = NexusType.Body.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(9.dp))
                OutlinedTextField(
                    value = persona, onValueChange = { persona = it.take(TeamFlow.MAX_ROLE_PERSONA) },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                    label = { Text("성향 · 지시 프롬프트", fontSize = 12.sp) },
                    placeholder = { Text("예: 사용자 경험을 먼저 생각하는 디자이너. 화면이 왜 불편한지 구체적으로 짚고 더 나은 배치를 제안한다.", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(9.dp))
                Text("전담 AI 모델", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
                Box {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(NexusColors.Panel2)
                            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(11.dp))
                            .bouncyClick { modelMenu = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                modelOptions.firstOrNull { it.first == model }?.second ?: if (model.isBlank()) "자동 배정" else model,
                                color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (model.isBlank()) "역할에 맞춰 서로 다른 AI를 자동으로 배정해요" else model,
                                color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 14.dp)
                    }
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }, shape = RoundedCornerShape(16.dp), containerColor = NexusColors.Panel) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("자동 배정", color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                    Text("등록된 모델을 역할에 맞춰 분산 배정", color = NexusColors.Dim, fontSize = 11.sp)
                                }
                            },
                            trailingIcon = { if (model.isBlank()) GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 15.dp) },
                            onClick = { model = ""; modelMenu = false },
                        )
                        modelOptions.forEach { (key, label) ->
                            DropdownMenuItem(
                                text = { Text(label, color = NexusColors.Text, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingIcon = { if (model == key) GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 15.dp) },
                                onClick = { model = key; modelMenu = false },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.weight(1f).clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                            .bouncyClick { formOpen = false }.padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) { Text("취소", color = NexusColors.Dim, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                    Row(
                        Modifier.weight(1f).clip(RoundedCornerShape(50)).background(if (name.isNotBlank()) NexusColors.Mist else NexusColors.Panel2)
                            .bouncyClick(enabled = enabled && name.isNotBlank()) { saveForm() }.padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) { Text("저장", color = if (name.isNotBlank()) NexusColors.Bg else NexusColors.Faint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

