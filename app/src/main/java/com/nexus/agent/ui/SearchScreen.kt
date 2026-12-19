package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.data.ChatSearch
import com.nexus.agent.data.ChatSession

/** 1.0.23 — 채팅검색: 모든 대화방 제목·메시지 본문을 실시간 키워드 검색하고 탭하면 그 대화방으로 점프 */
@Composable
fun SearchScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val sessions by app.sessionStore.sessions.collectAsState()
    var query by remember { mutableStateOf("") }
    val hits = remember(sessions, query) { ChatSearch.search(sessions, query) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader("채팅 검색", "지난 모든 대화방의 제목과 메시지 본문을 실시간으로 찾아요. 결과를 누르면 그 대화로 바로 이동해요.")
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel)
                .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(14.dp))
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.SEARCH, NexusColors.Dim, size = 16.dp)
            Spacer(Modifier.width(9.dp))
            BasicTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.weight(1f).padding(vertical = 10.dp).focusRequester(focusRequester),
                singleLine = true,
                textStyle = TextStyle(color = NexusColors.Text, fontSize = 14.sp, letterSpacing = (-0.15).sp),
                cursorBrush = SolidColor(NexusColors.Mist),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) Text("대화 제목·내용 검색 (예: 개츠비, 숙제, 날씨)", color = NexusColors.Faint, fontSize = 13.5.sp, maxLines = 1)
                        inner()
                    }
                },
            )
            if (query.isNotEmpty()) {
                CircleButton(Glyph.CLOSE, { query = "" }, size = 28.dp, bg = androidx.compose.ui.graphics.Color.Transparent, fg = NexusColors.Dim, iconSize = 12.dp)
            }
            Spacer(Modifier.width(2.dp))
        }
        Spacer(Modifier.height(10.dp))
        when {
            query.isBlank() -> HintLine("대화방 ${sessions.size}개의 제목과 메시지 본문을 한 글자씩 칠 때마다 바로 찾아요.")
            hits.isEmpty() -> EmptyHint(Glyph.SEARCH, "검색 결과가 없어요", "'$query' 가 들어간 대화를 찾지 못했어요.\n다른 키워드로 검색해 보세요.")
            else -> {
                Text(
                    "${hits.size}개 대화 · ${hits.sumOf { it.matches }}회 일치",
                    color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(start = 4.dp, bottom = 5.dp),
                )
                LazyColumn(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    items(hits, key = { it.session.id }) { hit ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(NexusColors.Panel)
                                .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(13.dp))
                                .clickable {
                                    if (app.agent.state.value.running) activity.toast("작업 중에는 대화방을 바꿀 수 없어요")
                                    else if (app.agent.switchSession(hit.session.id)) go(Screen.HOME)
                                }
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MonoIconBox(Glyph.SEARCH, size = 28.dp, icon = 13.dp)
                                Spacer(Modifier.width(9.dp))
                                Text(
                                    hit.session.title.ifBlank { ChatSession.DEFAULT_TITLE },
                                    color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                )
                                Text(ChatSession.timeLabel(hit.session.updatedAt), color = NexusColors.Faint, fontSize = 11.5.sp)
                                Spacer(Modifier.width(6.dp))
                                Badge("${hit.matches}", NexusColors.Mist)
                            }
                            if (hit.snippet.isNotBlank()) {
                                Text(
                                    hit.snippet, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 37.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
