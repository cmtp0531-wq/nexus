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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nexus.agent.face.FaceMatch
import com.nexus.agent.face.FaceProfileCalc
import com.nexus.agent.face.FaceSample
import com.nexus.agent.face.FaceSensitivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 1.0.63 — 학습할 5컷 자세 (정면 · 좌 · 우 · 위 · 아래) */
val FACE_ENROLL_POSES: List<String> = listOf("정면", "왼쪽으로 살짝", "오른쪽으로 살짝", "위로 살짝", "아래로 살짝")

/**
 * 1.0.63 — "내 얼굴 학습 & 인식" 전용 화면.
 *  ① 학습(등록) 모드: 안내에 따라 5컷을 촬영해 온디바이스 얼굴 프로필(face_profile.json)을 만든다.
 *  ② 실시간 인식 테스트 모드: 카메라 앞 얼굴이 내 얼굴인지 실시간 % 로 보여 준다.
 *  ③ 감도(엄격/보통/여유)와 자체 얼굴인식 앱 잠금 토글.
 * OS 생체인증(BiometricPrompt) 잠금과 완전히 별개로 동작한다.
 */
@Composable
fun FaceEnrollScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val profile by app.faceProfile.profile.collectAsState()
    val ver by app.settings.version.collectAsState()
    val s = app.settings
    val sensitivity = remember(ver) { FaceSensitivity.fromId(s.faceSensitivity) }
    val faceLockOn = remember(ver) { s.customFaceLockEnabled }

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok }
    var latest by remember { mutableStateOf<FaceSample?>(null) }
    var cameraError by remember { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(0) } // 0 = 학습(등록), 1 = 실시간 인식 테스트
    var pending by remember { mutableStateOf<List<FaceSample>>(emptyList()) }
    var notice by remember { mutableStateOf("") }

    val match: FaceMatch = remember(latest, profile, sensitivity) {
        FaceProfileCalc.match(profile, latest, sensitivity)
    }

    LaunchedEffect(Unit) {
        if (!granted) runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        ClaudePageHeader(
            "자체 얼굴인식 · 내 얼굴 학습",
            "NOX 가 내 얼굴을 직접 학습해 타인과 구분합니다. OS 생체인증과 별개로 동작하고, 카메라 영상 원본은 저장·전송하지 않고 숫자 특징만 기기에 저장해요.",
            trailing = {
                val p = profile
                when {
                    p == null -> Badge("미등록", NexusColors.Amber)
                    !FaceProfileCalc.hasValidEmbeddingProfile(p) -> Badge("재등록 필요", NexusColors.Amber)
                    else -> Badge("등록됨 ${p.sampleCount}컷", NexusColors.Green)
                }
            },
        )

        // 1.0.69 — 1.0.63~1.0.68 에서 등록한 임베딩 없는 구버전 프로필: 보안 강화를 위해 재등록 안내 (잠금에는 쓰지 않음)
        val legacyProfile = profile != null && !FaceProfileCalc.hasValidEmbeddingProfile(profile)
        if (legacyProfile) {
            SectionCard(
                "보안 강화를 위해 얼굴을 다시 등록해 주세요",
                "1.0.68 이하에서 등록한 예전 방식(20×20 패치) 프로필은 다른 사람 얼굴과 구분이 약해 이제 잠금에 쓰지 않아요. MobileFaceNet 딥러닝 임베딩 방식으로 5컷을 다시 촬영해 주세요.",
            ) {
                ClaudeButton("지금 다시 학습하기", { mode = 0; notice = "" }, primary = true, glyph = Glyph.CAMERA, compact = true)
            }
        }

        // ── 모드 선택 ──
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            ClaudeButton("① 학습 (5컷 등록)", { mode = 0; notice = "" }, primary = mode == 0, glyph = Glyph.CAMERA, compact = true)
            ClaudeButton("② 실시간 인식 테스트", { mode = 1; notice = "" }, primary = mode == 1, glyph = Glyph.SEARCH, compact = true)
        }

        // ── 카메라 미리보기 ──
        val camShape = RoundedCornerShape(18.dp)
        Box(
            Modifier.fillMaxWidth().height(330.dp).clip(camShape)
                .background(NexusColors.Panel)
                .border(1.dp, if (granted && latest != null) NexusColors.Mist.copy(alpha = 0.7f) else NexusColors.Line, camShape),
            contentAlignment = Alignment.Center,
        ) {
            if (granted) {
                // 1.0.64 — 학습·테스트 화면은 기존처럼 프리뷰를 보며 촬영한다(showPreview = true)
                FaceCameraPreview(
                    modifier = Modifier.fillMaxSize(),
                    showPreview = true,
                    onSample = { sample ->
                        latest = sample
                        if (sample == null) cameraError = ""
                    },
                    onError = { cameraError = it },
                )
                FaceGuideOverlay(matched = mode == 1 && match.matched, hasFace = latest != null, modifier = Modifier.fillMaxSize())
                Box(
                    Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(50))
                        .background(NexusColors.Bg.copy(alpha = 0.62f)).padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        when {
                            latest == null -> "얼굴을 타원 안에 맞춰 주세요"
                            latest?.eyesOpen == false -> "눈을 뜨고 화면을 봐 주세요"
                            mode == 0 -> "얼굴 인식됨 · 촬영할 수 있어요"
                            match.matched -> "내 얼굴 · 일치 ${match.percent}%"
                            profile == null -> "먼저 내 얼굴을 학습해 주세요"
                            else -> "등록되지 않은 얼굴 · ${match.percent}%"
                        },
                        color = if (latest != null) NexusColors.Text else NexusColors.Dim,
                        fontSize = 11.5.sp, fontWeight = FontWeight.Medium,
                    )
                }
            } else {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    GlyphIcon(Glyph.CAMERA, NexusColors.Dim, size = 28.dp)
                    Spacer(Modifier.height(8.dp))
                    Text("전면 카메라 권한이 필요해요", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("허용하면 얼굴 학습과 실시간 인식 테스트를 바로 할 수 있어요.", color = NexusColors.Dim, fontSize = 12.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    ClaudeButton("카메라 권한 허용", {
                        runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
                    }, primary = true, glyph = Glyph.CAMERA)
                }
            }
        }
        if (cameraError.isNotBlank()) {
            Text(cameraError, color = NexusColors.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }

        // ── 모드별 내용 ──
        if (mode == 0) {
            SectionCard(
                "학습 자세 안내 (${pending.size}/${FACE_ENROLL_POSES.size}컷)",
                "안내에 따라 5컷을 촬영하면 자세별 얼굴 특징(MobileFaceNet 임베딩)을 함께 저장해 조명·각도 변화에 강해져요. 눈을 뜨고 화면을 바라본 컷만 등록됩니다.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FACE_ENROLL_POSES.forEachIndexed { i, label ->
                        val done = i < pending.size
                        val current = i == pending.size
                        Box(
                            Modifier.size(26.dp).clip(CircleShape)
                                .background(if (done) NexusColors.Green else if (current) NexusColors.Mist else NexusColors.Panel2),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (done) GlyphIcon(Glyph.CHECK, NexusColors.Bg, size = 13.dp) else Text("${i + 1}", color = if (current) NexusColors.Bg else NexusColors.Dim, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                        if (i != FACE_ENROLL_POSES.lastIndex) Box(Modifier.width(10.dp).height(1.dp).background(NexusColors.Hairline))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (pending.size >= FACE_ENROLL_POSES.size) "5컷 촬영 완료!"
                    else "지금 자세: ${FACE_ENROLL_POSES[pending.size]} — 얼굴을 타원 안에 맞춘 뒤 [촬영]을 눌러 주세요",
                    color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton(
                        text = if (pending.size < FACE_ENROLL_POSES.size) "촬영 (${pending.size + 1}/${FACE_ENROLL_POSES.size}컷)" else "촬영 완료",
                        onClick = {
                            val sample = latest
                            if (sample == null) {
                                notice = "얼굴이 잘 보이지 않아요. 정면을 바라보고 조금 가까이 와 주세요."
                            } else if (!sample.eyesOpen) {
                                notice = "눈을 뜨고 화면을 봐 주세요. 눈을 감은 컷은 등록할 수 없어요."
                            } else if (!FaceProfileCalc.isValidEmbedding(sample.embedding)) {
                                notice = "얼굴 특징(임베딩)을 추출하지 못했어요. 얼굴을 정면으로 비추고 다시 촬영해 주세요."
                            } else if (pending.size < FACE_ENROLL_POSES.size) {
                                val next = pending + sample.copy(pose = FACE_ENROLL_POSES[pending.size], createdAt = System.currentTimeMillis())
                                pending = next
                                if (next.size >= FACE_ENROLL_POSES.size) {
                                    val ok = app.faceProfile.enroll(next)
                                    if (ok) {
                                        activity.toast("내 얼굴 학습 완료 — ${next.size}컷을 등록했어요")
                                        notice = "학습 완료 · ${next.size}컷 등록됨"
                                        pending = emptyList()
                                    } else {
                                        notice = app.faceProfile.lastError.value.ifBlank { "학습 저장에 실패했어요" }
                                    }
                                } else {
                                    notice = "${next.size}컷 저장됨 · 다음 자세: ${FACE_ENROLL_POSES[next.size]}"
                                }
                            }
                        },
                        enabled = pending.size < FACE_ENROLL_POSES.size,
                        primary = true, glyph = Glyph.CAMERA,
                    )
                    if (pending.isNotEmpty()) {
                        ClaudeButton("처음부터", { pending = emptyList(); notice = "촬영한 컷을 비웠어요" }, compact = true)
                    }
                    if (profile != null) {
                        ClaudeButton(
                            "초기화 / 재학습",
                            {
                                app.faceProfile.clear()
                                pending = emptyList()
                                notice = "등록된 얼굴을 지웠어요. 다시 5컷을 촬영해 주세요."
                                activity.toast("등록된 얼굴을 초기화했어요")
                            },
                            compact = true, glyph = Glyph.TRASH,
                        )
                    }
                }
                if (notice.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(notice, color = NexusColors.Amber, fontSize = 12.sp, lineHeight = 17.sp)
                }
                if (profile != null) {
                    Spacer(Modifier.height(10.dp))
                    Badge(
                        "등록됨 · ${profile!!.sampleCount}컷 · " + formatEnrolledAt(profile!!.enrolledAt),
                        NexusColors.Green,
                    )
                }
            }
        } else {
            SectionCard(
                "실시간 인식 테스트",
                "카메라 앞에 선 얼굴이 학습된 내 얼굴과 얼마나 비슷한지 실시간으로 보여 줘요. 다른 사람 얼굴로도 테스트해 보세요.",
            ) {
                if (profile == null) {
                    Text("먼저 ① 학습(등록) 모드에서 내 얼굴 5컷을 촬영해 주세요.", color = NexusColors.Amber, fontSize = 12.5.sp)
                } else {
                    val (label, color) = when {
                        latest == null -> "얼굴이 보이지 않아요" to NexusColors.Dim
                        latest?.eyesOpen == false -> "눈을 뜨고 화면을 봐 주세요" to NexusColors.Amber
                        match.matched -> "내 얼굴 (일치 ${match.percent}%)" to NexusColors.Green
                        else -> "등록되지 않은 얼굴 (${match.percent}%)" to NexusColors.Amber
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
                        Text(label, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { if (latest != null) match.score.coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                        color = if (match.matched) NexusColors.Green else NexusColors.Mist,
                        trackColor = NexusColors.Panel2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "점수 ${match.percent}% · 기준 ${sensitivity.label} ${match.thresholdPercent}% 이상이면 내 얼굴 · 최고 ${(match.best * 100).toInt()}% / 상위 평균 ${(match.topAverage * 100).toInt()}%" +
                            if (match.embeddingUsed) " · MobileFaceNet 임베딩" else " · 구버전 패치(재등록 권장)",
                        color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp,
                    )
                }
            }
        }

        // ── 감도 설정 ──
        SectionCard("인식 감도", "값이 높을수록 다른 사람을 거절하는 기준이 엄격해지고, 낮을수록 안경·조명 변화에 잘 열려요.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FaceSensitivity.entries.forEach { opt ->
                    FilterChip(
                        selected = sensitivity == opt,
                        onClick = {
                            s.faceSensitivity = opt.id
                            activity.toast("감도를 '${opt.label}'(${opt.thresholdPercent}%)로 바꿨어요")
                        },
                        label = { Text("${opt.label} ${opt.thresholdPercent}%") },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("지금 설정: ${sensitivity.label} (${sensitivity.thresholdPercent}% 이상 일치 시 내 얼굴) — ${sensitivity.hint}", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp)
        }

        // ── 자체 얼굴인식 앱 잠금 ──
        SectionCard(
            "자체 얼굴인식 앱 잠금",
            "OS 생체인증 잠금과 별개입니다. 켜 두면 앱을 새로 열거나 백그라운드에서 돌아올 때 OS 생체인증 창 대신 자체 학습한 내 얼굴 카메라로 잠금을 풀어요. 등록된 얼굴이 없으면 자동으로 잠기지 않습니다.",
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("자체 얼굴인식 잠금 사용", color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Text(
                        when {
                            faceLockOn && profile != null -> "켜짐 — 앱을 다시 열 때 학습한 내 얼굴로 잠금 해제"
                            faceLockOn && profile == null -> "켜짐이지만 등록된 얼굴이 없어 지금은 잠기지 않아요 — 먼저 5컷을 학습해 주세요"
                            else -> "꺼짐"
                        },
                        color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                NexusSwitch(faceLockOn) { on ->
                    s.customFaceLockEnabled = on
                    activity.toast(
                        if (on && profile == null) "켜짐 — 내 얼굴을 먼저 학습해야 잠금이 동작해요"
                        else if (on) "자체 얼굴인식 잠금을 켰어요" else "자체 얼굴인식 잠금을 껐어요",
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "개인정보: 카메라 영상·얼굴 사진 원본은 저장하거나 외부로 보내지 않아요. 기기 안 face_profile.json 에는 MobileFaceNet 192차원 임베딩 숫자, 조명을 보정한 20×20 명암 패치 숫자, 얼굴 비율 숫자만 저장됩니다.",
                color = NexusColors.Faint, fontSize = 11.sp, lineHeight = 15.5.sp,
            )
        }

        Spacer(Modifier.height(4.dp))
        ClaudeButton("설정으로 돌아가기", { go(Screen.SETTINGS) }, compact = true, glyph = Glyph.BACK)
    }
}

private fun formatEnrolledAt(ms: Long): String =
    if (ms <= 0L) "등록 시각 없음"
    else runCatching { SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA).format(Date(ms)) }.getOrDefault("등록 시각 없음")
