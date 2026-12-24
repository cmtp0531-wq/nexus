package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nexus.agent.face.FaceProfileCalc
import com.nexus.agent.face.FaceSample
import com.nexus.agent.face.FaceSensitivity

/**
 * 1.0.63 — 자체 학습 얼굴인식 잠금 화면.
 * OS BiometricPrompt 대신 전면 카메라로 비친 얼굴이 학습된 내 얼굴과 일치하면 즉시 잠금을 푼다.
 *  - 학습된 프로필이 없으면 잠그지 않고 바로 통과(안전 방어).
 *  - 카메라 권한이 없거나 카메라를 못 열면 기기 생체인증·화면 잠금으로 대신 열 수 있고,
 *    둘 다 불가능할 때만 두 번 눌러 확인하는 긴급 잠금 해제를 제공해 잠금 먹통을 막는다.
 */
@Composable
fun CustomFaceLockOverlay(
    activity: MainActivity,
    agentName: String,
    notice: String,
    onUnlocked: () -> Unit,
) {
    val app = activity.app
    val context = LocalContext.current
    val profile by app.faceProfile.profile.collectAsState()
    val ver by app.settings.version.collectAsState()
    val sensitivity = remember(ver) { FaceSensitivity.fromId(app.settings.faceSensitivity) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok }
    var latest by remember { mutableStateOf<FaceSample?>(null) }
    var cameraError by remember { mutableStateOf("") }
    var unlockedSent by remember { mutableStateOf(false) }
    var bioPrompting by remember { mutableStateOf(false) }
    var bioError by remember { mutableStateOf("") }
    var emergencyArmed by remember { mutableStateOf(false) }
    val biometricAvailable = remember { runCatching { BiometricLock.canAuthenticate(activity) }.getOrDefault(false) }

    val match = remember(latest, profile, sensitivity) { FaceProfileCalc.match(profile, latest, sensitivity) }

    LaunchedEffect(Unit) {
        if (granted) return@LaunchedEffect
        runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
    }
    // 등록된 얼굴이 없으면 자체 얼굴 잠금이 성립하지 않으므로 절대 가두지 않는다
    LaunchedEffect(profile) {
        if (profile == null && !unlockedSent) {
            unlockedSent = true
            onUnlocked()
        }
    }
    LaunchedEffect(match.matched, profile) {
        if (profile != null && match.matched && !unlockedSent) {
            unlockedSent = true
            onUnlocked()
        }
    }

    Box(
        Modifier.fillMaxSize().background(NexusColors.Bg).safeDrawingPadding().padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            NoxLogoMark(modifier = Modifier.height(56.dp), tint = NexusColors.Mist)
            Spacer(Modifier.height(12.dp))
            Text(
                "$agentName 잠금",
                color = NexusColors.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "자체 학습한 내 얼굴로 잠금을 풀어요",
                color = NexusColors.Dim, fontSize = 12.5.sp, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))

            val shape = RoundedCornerShape(20.dp)
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.82f).clip(shape)
                    .background(NexusColors.Panel)
                    .border(1.dp, if (match.matched) NexusColors.Green.copy(alpha = 0.7f) else NexusColors.Line, shape),
                contentAlignment = Alignment.Center,
            ) {
                if (granted) {
                    FaceCameraPreview(
                        modifier = Modifier.fillMaxSize(),
                        onSample = { s ->
                            latest = s
                            if (s == null) cameraError = ""
                        },
                        onError = { cameraError = it },
                    )
                    FaceGuideOverlay(
                        matched = match.matched,
                        hasFace = latest != null,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Column(
                        Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "얼굴을 보려면 카메라 권한이 필요해요",
                            color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "영상 원본은 저장·전송하지 않고 숫자 특징만 기기 안에서 비교해요",
                            color = NexusColors.Dim, fontSize = 11.5.sp, textAlign = TextAlign.Center, lineHeight = 16.sp,
                        )
                        Spacer(Modifier.height(12.dp))
                        ClaudeButton("카메라 권한 허용", {
                            runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
                        }, primary = true, glyph = Glyph.CAMERA)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            val status = when {
                profile == null -> "등록된 얼굴이 없어 잠금을 건너뛰어요"
                !granted -> "카메라 권한을 허용해 주세요"
                latest == null -> "얼굴을 카메라 안에 비춰 주세요"
                match.matched -> "내 얼굴 · 일치 ${match.percent}% — 잠금 해제 중"
                else -> "등록된 얼굴과 달라요 · ${match.percent}% (기준 ${match.thresholdPercent}%)"
            }
            Text(
                status,
                color = when {
                    match.matched && latest != null -> NexusColors.Green
                    latest != null && profile != null -> NexusColors.Amber
                    else -> NexusColors.Dim
                },
                fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (profile != null && latest != null) match.score.coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                color = if (match.matched) NexusColors.Green else NexusColors.Mist,
                trackColor = NexusColors.Panel2,
            )
            val errorText = cameraError.ifBlank { bioError }.ifBlank { notice }
            if (errorText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(errorText, color = NexusColors.Amber, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 17.sp)
            }

            Spacer(Modifier.height(14.dp))
            if (biometricAvailable) {
                ClaudeButton(
                    text = if (bioPrompting) "생체인증 창 여는 중…" else "기기 생체인증·화면 잠금으로 열기",
                    onClick = {
                        if (bioPrompting) return@ClaudeButton
                        bioPrompting = true
                        bioError = ""
                        BiometricLock.prompt(
                            activity,
                            onSuccess = {
                                bioPrompting = false
                                if (!unlockedSent) {
                                    unlockedSent = true
                                    onUnlocked()
                                }
                            },
                            onError = { msg ->
                                bioPrompting = false
                                bioError = msg.take(120)
                            },
                        )
                    },
                    glyph = Glyph.PIN, compact = true,
                )
            } else if (!granted || cameraError.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "카메라 권한도 기기 생체인증도 쓸 수 없어요. 두 번 누르면 잠금을 풀고 설정에서 자체 얼굴 잠금을 끌 수 있게 해요.",
                    color = NexusColors.Faint, fontSize = 11.sp, textAlign = TextAlign.Center, lineHeight = 15.sp,
                )
                Spacer(Modifier.height(6.dp))
                ClaudeButton(
                    text = if (emergencyArmed) "한 번 더 누르면 긴급 잠금 해제" else "긴급 잠금 해제",
                    onClick = {
                        if (emergencyArmed) {
                            if (!unlockedSent) {
                                unlockedSent = true
                                onUnlocked()
                            }
                        } else emergencyArmed = true
                    },
                    compact = true, primary = emergencyArmed,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "감도: ${sensitivity.label} (${sensitivity.thresholdPercent}% 이상 일치 시 해제) · 설정에서 바꿀 수 있어요",
                color = NexusColors.Faint, fontSize = 10.5.sp, textAlign = TextAlign.Center,
            )
        }
    }
}

/** 얼굴 위치 가이드 타원 + 상태 점 (미리보기 위에 겹쳐 그린다) */
@Composable
internal fun FaceGuideOverlay(matched: Boolean, hasFace: Boolean, modifier: Modifier = Modifier) {
    val tint = when {
        matched -> NexusColors.Green
        hasFace -> NexusColors.Mist
        else -> Color.White.copy(alpha = 0.45f)
    }
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = 3.dp.toPx()
        drawOval(
            color = tint,
            topLeft = androidx.compose.ui.geometry.Offset(w * 0.18f, h * 0.12f),
            size = androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.76f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
        )
    }
}
