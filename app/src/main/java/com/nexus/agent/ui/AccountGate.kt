package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.data.AccountAccess

/**
 * 1.0.65 — 로그아웃 상태에서는 "기본 채팅만" 허용한다.
 *  - 계정 귀속 기능(API 키 · AI 엔진 · 금고 · 플러그인 · 자체 얼굴인식 · 목소리 등록 · 기억 · 설정)은
 *    화면을 열 때 이 안내로 잠그고 로그인 화면(CloudScreen)으로 안내한다.
 *  - 기본 채팅 입력창은 이 게이트를 거치지 않으므로 로그인 없이도 그대로 쓸 수 있다.
 */
@Composable
fun LoginRequiredScreen(activity: MainActivity, feature: String, go: (Screen) -> Unit, content: @Composable () -> Unit) {
    val account by activity.app.sync.account.collectAsState()
    if (AccountAccess.canUse(feature, account)) {
        content()
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 26.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ClaudePageHeader(AccountAccess.featureLabel(feature), "로그아웃 상태예요 · 기본 채팅만 사용할 수 있어요")
        Spacer(Modifier.height(6.dp))
        LoginRequiredCard(activity, go)
    }
}

/** 설정 화면 등에 끼워 넣는 로그인 안내 카드 */
@Composable
fun LoginRequiredCard(activity: MainActivity, go: (Screen) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(shape).background(NexusColors.Panel)
            .border(0.6.dp, NexusColors.Amber.copy(alpha = 0.4f), shape).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.CLOUD, size = 32.dp, icon = 16.dp)
            Spacer(Modifier.width(10.dp))
            Text("로그인 후 사용할 수 있어요", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            AccountAccess.LOGIN_REQUIRED_MESSAGE,
            color = NexusColors.Dim, fontSize = 12.5.sp, lineHeight = 18.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "지금은 기본 채팅만 열려 있어요. 로그인하면 이 계정의 API 키 · 설정 · 금고 · 플러그인 · 대화방 · 기억 · 얼굴인식 · 내 목소리 정보가 계정별로 저장되고 다른 기기에서도 그대로 복원돼요.",
            color = NexusColors.Faint, fontSize = 11.5.sp, lineHeight = 16.5.sp,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ClaudeButton("로그인 · 회원가입 하러 가기", { go(Screen.CLOUD) }, primary = true, glyph = Glyph.CLOUD)
        }
    }
}
