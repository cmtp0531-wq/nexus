package com.nexus.agent.ui

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * 1.0.41 — 앱 잠금(얼굴인식 · 생체인증) 정책 (순수 Kotlin · 단위 테스트 대상).
 *
 * - 앱을 새로 열 때(콜드 스타트) 잠근다.
 * - 백그라운드에 있다가 [RELOCK_AFTER_MS] 이상 지나 돌아오면 다시 잠근다.
 *   (파일 선택기·권한 창처럼 잠깐 다녀오는 전환에서는 잠그지 않는다)
 */
object LockPolicy {
    const val RELOCK_AFTER_MS = 10_000L

    fun shouldLockOnResume(enabled: Boolean, locked: Boolean, backgroundedMs: Long): Boolean {
        if (!enabled) return false
        if (locked) return true
        return backgroundedMs >= RELOCK_AFTER_MS
    }

    fun shouldUnlock(success: Boolean, error: Boolean = false): Boolean = success && !error
}

/** 1.0.41 — BiometricPrompt(얼굴인식 · 생체인증 · 기기 화면 잠금) 래퍼 */
object BiometricLock {
    const val PROMPT_TITLE = "NOX 잠금 해제"
    const val PROMPT_SUBTITLE = "얼굴인식 또는 생체인증으로 잠금을 풀어 주세요"
    const val UNAVAILABLE_MESSAGE =
        "이 기기에는 화면 잠금(비밀번호·패턴·지문·얼굴)이 설정돼 있지 않아요. 기기 설정에서 화면 잠금을 먼저 등록해 주세요."
    const val FAILED_MESSAGE = "잠금 해제에 실패했어요. 다시 시도해 주세요."

    private const val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun canAuthenticate(activity: FragmentActivity): Boolean =
        runCatching {
            BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(false)

    fun prompt(activity: FragmentActivity, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) =
                onError(errString.toString().ifBlank { FAILED_MESSAGE })
            override fun onAuthenticationFailed() {
                // 얼굴이 맞지 않음 — 시스템이 곧바로 다시 시도할 수 있게 하고, 화면은 잠긴 채로 둔다
            }
        }
        runCatching {
            val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(PROMPT_TITLE)
                .setSubtitle(PROMPT_SUBTITLE)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
            prompt.authenticate(info)
        }.onFailure { onError(it.message ?: it.javaClass.simpleName) }
    }
}

/** 1.0.41 — 잠금 상태에서 화면 전체를 덮는 오버레이 */
@Composable
fun AppLockOverlay(agentName: String, notice: String, onUnlock: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(NexusColors.Bg).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            NoxLogoMark(modifier = Modifier.height(72.dp), tint = NexusColors.Mist)
            Spacer(Modifier.height(18.dp))
            Text(
                "$agentName 잠금",
                color = NexusColors.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "얼굴인식 또는 생체인증으로 잠금을 풀어 주세요.",
                color = NexusColors.Dim, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 19.sp,
            )
            if (notice.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(notice, color = NexusColors.Amber, fontSize = 12.5.sp, textAlign = TextAlign.Center, lineHeight = 18.sp)
            }
            Spacer(Modifier.height(20.dp))
            ClaudeButton("얼굴인식으로 잠금 해제", onUnlock, primary = true, glyph = Glyph.PIN)
        }
    }
}
