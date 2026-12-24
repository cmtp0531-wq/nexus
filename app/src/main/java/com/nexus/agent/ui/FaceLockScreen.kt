package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nexus.agent.face.FaceIdScan
import com.nexus.agent.face.FaceProfileCalc
import com.nexus.agent.face.FaceSample
import com.nexus.agent.face.FaceSensitivity
import kotlinx.coroutines.delay

/**
 * 1.0.63 — 자체 학습 얼굴인식 잠금 화면.
 * 1.0.64 — 카메라 프리뷰·실시간 점수/막대바를 걷어내고, 아이폰 Face ID처럼 화면 중앙의
 *          깔끔한 스캔 아이콘(둥근 네 모서리 브래킷 + 얼굴 윤곽 + 미소)만 보여 준다.
 *          카메라는 프리뷰 없이 ImageAnalysis로만 조용히 분석하고, 일치하면 초록 체크로 전환한 뒤
 *          약 250ms 뒤 잠금을 푼다.
 *  - 학습된 프로필이 없으면 잠그지 않고 바로 통과(안전 방어).
 *  - 카메라 권한이 없거나 카메라를 못 열면 기기 생체인증·화면 잠금으로 대신 열 수 있고,
 *    둘 다 불가능할 때만 두 번 눌러 확인하는 긴급 잠금 해제를 제공해 잠금 먹통을 막는다.
 * 1.0.68 — 일치 판정 뒤 250ms 성공 체크 유지 중 카메라 프레임이 바뀌어(match.matched=false · profile 갱신)
 *          LaunchedEffect 가 취소되면 unlockedSent=true 인 채 onUnlocked() 가 영영 불리지 않던 문제를 고쳤다.
 *          이제 일치 시에는 unlockedSent 만 세우고, 별도 LaunchedEffect(unlockedSent) 가 250ms 뒤
 *          반드시 rememberUpdatedState(onUnlocked) 를 호출한다.
 * 1.0.69 — MobileFaceNet 임베딩 + 눈 뜸(주시) + 엄격한 기하 + 연속 2프레임(약 0.2초) 일치 확정.
 *          - 임베딩이 없는 구버전(1.0.63~1.0.68) 프로필은 잠금에 쓰지 않고 바로 통과시켜 재등록을 안내한다(잠금 먹통 방지).
 *          - 1프레임만 일치한 결과(우연한 스침)는 FaceIdScan.gateMatch 로 matched=false 가 되어 해제되지 않는다.
 *          - 눈을 감으면 EYES_CLOSED 상태로 "눈을 뜨고 화면을 봐 주세요" 를 보여 주고 해제하지 않는다.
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
    val storedProfile by app.faceProfile.profile.collectAsState()
    // 1.0.69 — MobileFaceNet 임베딩이 없는 구버전(1.0.63~1.0.68) 프로필은 잠금에 쓰지 않는다 (잠금에 가두지 않고 바로 통과 + 재등록 안내)
    val profile = remember(storedProfile) { storedProfile?.takeIf { FaceProfileCalc.hasValidEmbeddingProfile(it) } }
    val ver by app.settings.version.collectAsState()
    val sensitivity = remember(ver) { FaceSensitivity.fromId(app.settings.faceSensitivity) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok }
    var latest by remember { mutableStateOf<FaceSample?>(null) }
    var sampleSeen by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf("") }
    var unlockedSent by remember { mutableStateOf(false) }
    // 1.0.69 — 연속 일치 프레임 수 (2프레임 ≈ 0.2초 연속 일치해야 잠금 해제 확정)
    var matchStreak by remember { mutableIntStateOf(0) }
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)
    var bioPrompting by remember { mutableStateOf(false) }
    var bioError by remember { mutableStateOf("") }
    var emergencyArmed by remember { mutableStateOf(false) }
    val biometricAvailable = remember { runCatching { BiometricLock.canAuthenticate(activity) }.getOrDefault(false) }

    val rawMatch = remember(latest, profile, sensitivity) { FaceProfileCalc.match(profile, latest, sensitivity) }
    // 1.0.69 — 우연한 1프레임 스침 차단: 연속 2프레임(약 0.2초) 일치해야만 matched=true 로 확정한다
    val match = remember(rawMatch, matchStreak) { FaceIdScan.gateMatch(rawMatch, matchStreak) }

    LaunchedEffect(Unit) {
        if (granted) return@LaunchedEffect
        runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
    }
    // 등록된 얼굴이 없으면(유효한 임베딩 프로필이 없으면) 자체 얼굴 잠금이 성립하지 않으므로 절대 가두지 않는다
    LaunchedEffect(profile) {
        matchStreak = 0
        if (FaceIdScan.shouldBypassWithoutProfile(profile != null, unlockedSent)) {
            unlockedSent = true
            currentOnUnlocked()
        }
    }
    // 1.0.68 — 일치 판정만 기록한다. 이 효과는 match.matched·profile 이 바뀔 때마다 재시작되지만
    // 아래 LaunchedEffect(unlockedSent) 는 unlockedSent 가 true 로 유지되는 한 취소되지 않는다.
    LaunchedEffect(match.matched, profile) {
        if (FaceIdScan.shouldUnlock(profile != null, match.matched, unlockedSent)) {
            unlockedSent = true
        }
    }
    // 일치 → 초록 체크(Face ID 성공 표시)를 약 250ms 보여 준 뒤 반드시 잠금 해제
    LaunchedEffect(unlockedSent) {
        if (unlockedSent) {
            delay(FaceIdScan.SUCCESS_HOLD_MS)
            currentOnUnlocked()
        }
    }

    val phase = FaceIdScan.phase(
        hasProfile = profile != null,
        granted = granted,
        sampleSeen = sampleSeen,
        hasFace = latest != null,
        matched = match.matched,
        unlocked = unlockedSent,
        eyesOpen = latest?.eyesOpen ?: true,
        confirming = rawMatch.matched && !match.matched,
    )
    val statusColor = when (FaceIdScan.tone(phase)) {
        FaceIdScan.Tone.SUCCESS -> NexusColors.Green
        FaceIdScan.Tone.SCANNING -> NexusColors.Mist
        FaceIdScan.Tone.WARN -> NexusColors.Amber
        FaceIdScan.Tone.IDLE -> NexusColors.Dim
    }

    Box(
        Modifier.fillMaxSize().background(NexusColors.Bg).safeDrawingPadding().padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        // 1.0.64 — 카메라 프리뷰 숨김 모드: 화면에 영상 없이 ImageAnalysis만 조용히 돌린다
        // 1.0.68 — 잠금 해제 확정(unlockedSent) 뒤에는 카메라 분석을 바로 멈춘다
        if (granted && profile != null && !unlockedSent) {
            FaceCameraPreview(
                showPreview = false,
                onSample = { s ->
                    sampleSeen = true
                    latest = s
                    if (s == null) cameraError = ""
                    // 1.0.69 — 프레임이 들어올 때마다 연속 일치 횟수를 갱신한다 (눈 감음 · 불일치 · 얼굴 없음 → 0)
                    val frameMatch = FaceProfileCalc.match(profile, s, sensitivity)
                    matchStreak = FaceIdScan.nextStreak(matchStreak, frameMatch.matched, s?.eyesOpen == true)
                },
                onError = { cameraError = it },
            )
        }
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            NoxLogoMark(modifier = Modifier.height(44.dp), tint = NexusColors.Mist)
            Spacer(Modifier.height(14.dp))
            Text(
                "$agentName 잠금",
                color = NexusColors.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp,
            )
            Spacer(Modifier.height(30.dp))

            // Face ID 스타일 스캔 아이콘 — 프리뷰·점수·막대바 없이 이것만
            FaceIdIcon(phase = phase)
            Spacer(Modifier.height(22.dp))

            Text(
                FaceIdScan.statusText(phase),
                color = statusColor,
                fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
            )

            val errorText = cameraError.ifBlank { bioError }.ifBlank { notice }
            if (errorText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(errorText, color = NexusColors.Amber, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 17.sp)
            }

            Spacer(Modifier.height(26.dp))
            if (!granted && profile != null) {
                ClaudeButton("카메라 권한 허용", {
                    runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
                }, primary = true, glyph = Glyph.CAMERA, compact = true)
                Spacer(Modifier.height(10.dp))
            }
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
            Spacer(Modifier.height(14.dp))
            Text(
                "감도: ${sensitivity.label} (${sensitivity.thresholdPercent}% 이상 · ${FaceIdScan.REQUIRED_CONSECUTIVE_MATCHES}프레임 연속 일치 시 해제) · 설정에서 바꿀 수 있어요",
                color = NexusColors.Faint, fontSize = 10.5.sp, textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 1.0.64 — Face ID 스타일 스캔 아이콘.
 *  - 둥근 사각 모서리 브래킷 4개 + 얼굴 윤곽(눈 2개·미소)을 그린다.
 *  - 스캔 중에는 아이콘 테두리 바깥으로 은은한 회전 호와 펄스가 돈다.
 *  - 인식 성공([FaceIdScan.Phase.UNLOCKED]) 시 초록색 체크로 부드럽게 전환된다.
 */
@Composable
internal fun FaceIdIcon(phase: FaceIdScan.Phase, modifier: Modifier = Modifier) {
    val success = phase == FaceIdScan.Phase.UNLOCKED
    val scanning = FaceIdScan.showsScanAnimation(phase)
    val toneColor = when (FaceIdScan.tone(phase)) {
        FaceIdScan.Tone.SUCCESS -> NexusColors.Green
        FaceIdScan.Tone.SCANNING -> NexusColors.Mist
        FaceIdScan.Tone.WARN -> NexusColors.Amber
        FaceIdScan.Tone.IDLE -> NexusColors.Dim
    }
    val tint by animateColorAsState(if (success) NexusColors.Green else toneColor, tween(220), label = "faceIdTint")
    val successProgress by animateFloatAsState(
        if (success) 1f else 0f, tween(260, easing = FastOutSlowInEasing), label = "faceIdSuccess",
    )
    val transition = rememberInfiniteTransition(label = "faceIdScan")
    val pulse by transition.animateFloat(
        initialValue = 0.4f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(FaceIdScan.PULSE_PERIOD_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "faceIdPulse",
    )
    val sweep by transition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(FaceIdScan.SWEEP_PERIOD_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "faceIdSweep",
    )

    Canvas(modifier.size(FaceIdScan.ICON_SIZE_DP.dp)) {
        val s = size.minDimension
        val center = Offset(s / 2f, s / 2f)
        val stroke = s * 0.045f
        val dim = if (scanning) pulse else 1f

        // 은은한 원형 배경 + 스캔 중 회전 호
        drawCircle(color = tint.copy(alpha = if (success) 0.10f else 0.05f * dim), radius = s * 0.46f, center = center)
        if (scanning) {
            val ringInset = s * 0.025f
            rotate(sweep, pivot = center) {
                drawArc(
                    color = tint.copy(alpha = 0.55f * dim),
                    startAngle = -90f, sweepAngle = 96f, useCenter = false,
                    topLeft = Offset(ringInset, ringInset),
                    size = Size(s - ringInset * 2f, s - ringInset * 2f),
                    style = Stroke(width = stroke * 0.5f, cap = StrokeCap.Round),
                )
                drawArc(
                    color = tint.copy(alpha = 0.20f * dim),
                    startAngle = 110f, sweepAngle = 64f, useCenter = false,
                    topLeft = Offset(ringInset, ringInset),
                    size = Size(s - ringInset * 2f, s - ringInset * 2f),
                    style = Stroke(width = stroke * 0.5f, cap = StrokeCap.Round),
                )
            }
        }

        // 얼굴 글리프(브래킷 + 눈 + 미소) — 성공 시 사라지고 체크가 그려진다
        val glyphAlpha = (1f - successProgress).coerceIn(0f, 1f)
        if (glyphAlpha > 0.01f) {
            val g = tint.copy(alpha = glyphAlpha * (if (success) 1f else dim))
            val b = s * 0.15f          // 브래킷이 시작하는 안쪽 여백
            val arm = s * 0.19f        // 브래킷 팔 길이
            val cr = s * 0.13f         // 모서리 둥글기
            val corner = Path().apply {
                moveTo(b, b + arm)
                lineTo(b, b + cr)
                quadraticTo(b, b, b + cr, b)
                lineTo(b + arm, b)
            }
            for (deg in listOf(0f, 90f, 180f, 270f)) {
                rotate(deg, pivot = center) {
                    drawPath(corner, g, style = Stroke(width = stroke, cap = StrokeCap.Round))
                }
            }
            // 눈 2개
            drawCircle(color = g, radius = s * 0.030f, center = Offset(s * 0.385f, s * 0.425f))
            drawCircle(color = g, radius = s * 0.030f, center = Offset(s * 0.615f, s * 0.425f))
            // 미소 (아래쪽 반원 호)
            val smileR = s * 0.135f
            drawArc(
                color = g,
                startAngle = 22f, sweepAngle = 136f, useCenter = false,
                topLeft = Offset(center.x - smileR, s * 0.49f - smileR),
                size = Size(smileR * 2f, smileR * 2f),
                style = Stroke(width = stroke * 0.85f, cap = StrokeCap.Round),
            )
        }

        // 성공 체크 — 앞쪽 획 → 뒤쪽 획 순서로 그려진다
        val p = successProgress.coerceIn(0f, 1f)
        if (p > 0.01f) {
            val p0 = Offset(s * 0.28f, s * 0.53f)
            val p1 = Offset(s * 0.44f, s * 0.69f)
            val p2 = Offset(s * 0.73f, s * 0.35f)
            val len1 = (p1 - p0).getDistance()
            val len2 = (p2 - p1).getDistance()
            val split = len1 / (len1 + len2)
            val t1 = (p / split).coerceIn(0f, 1f)
            val t2 = ((p - split) / (1f - split)).coerceIn(0f, 1f)
            val checkColor = NexusColors.Green
            drawLine(
                checkColor,
                p0, Offset(p0.x + (p1.x - p0.x) * t1, p0.y + (p1.y - p0.y) * t1),
                strokeWidth = stroke * 1.15f, cap = StrokeCap.Round,
            )
            if (t2 > 0f) {
                drawLine(
                    checkColor,
                    p1, Offset(p1.x + (p2.x - p1.x) * t2, p1.y + (p2.y - p1.y) * t2),
                    strokeWidth = stroke * 1.15f, cap = StrokeCap.Round,
                )
            }
        }
    }
}

/** 얼굴 위치 가이드 타원 + 상태 점 (학습 화면 미리보기 위에 겹쳐 그린다) */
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
            topLeft = Offset(w * 0.18f, h * 0.12f),
            size = Size(w * 0.64f, h * 0.76f),
            style = Stroke(width = stroke),
        )
    }
}
