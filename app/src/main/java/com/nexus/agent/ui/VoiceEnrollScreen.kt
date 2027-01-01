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
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.rememberCoroutineScope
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
import com.nexus.agent.voice.VoiceMatchSensitivity
import com.nexus.agent.voice.VoiceProfile
import com.nexus.agent.voice.VoiceTestReading
import kotlinx.coroutines.launch
import java.util.Locale

/** 1.0.67 — 5단계 목소리 학습 안내 (평상시 · 질문 톤 · 호출어 1·2 · 호출어+명령 연결) */
data class VoiceEnrollStep(val text: String, val hint: String, val wake: Boolean)

val VOICE_ENROLL_STEPS: List<VoiceEnrollStep> = listOf(
    VoiceEnrollStep("안녕하세요, 오늘도 좋은 하루 보내세요", "평상시 말투", wake = false),
    VoiceEnrollStep("지금 몇 시야? 오늘 날씨 알려줘", "질문 톤", wake = false),
    VoiceEnrollStep("헤이 녹스", "호출어 1 — 호출어 음향 시그니처를 함께 학습해요", wake = true),
    VoiceEnrollStep("녹스야", "호출어 2", wake = true),
    VoiceEnrollStep("헤이 녹스, 오늘 일정 확인해 줘", "호출어 + 명령 연결", wake = true),
)

/**
 * 1.0.67 — "내 목소리 학습 & 실시간 테스트" 전용 화면.
 *  ① 5단계 가이드 학습: 단계마다 안내 문장을 읽고 녹음한다. 실시간 음량 게이지(dB·RMS 바)를 보며,
 *     무음이거나 발화가 너무 짧으면(유효 프레임 5개 미만) 저장하지 않고 다시 말하도록 안내한다.
 *     한 단계씩 녹음·재녹음 할 수 있고, 5단계를 마치면 다중 샘플을 병합해 저장하고 계정에 동기화(onChange)한다.
 *     호출어 단계(3~5)에서는 호출어 음향 시그니처(8구간 × 12밴드)도 함께 뽑아 저장한다.
 *  ② 실시간 목소리 테스트: 버튼을 누르면 마이크 입력을 실시간으로 분석해 현재 일치율(%) · 통과 여부를 보여 준다.
 *     감도(엄격 / 보통 / 여유)를 고를 수 있다.
 */
@Composable
fun VoiceEnrollScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile by app.voiceProfile.profile.collectAsState()
    val recording by app.voiceProfile.recording.collectAsState()
    val liveLevel by app.voiceProfile.liveLevel.collectAsState()
    val liveDb by app.voiceProfile.liveDb.collectAsState()
    val lastError by app.voiceProfile.lastError.collectAsState()

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok }
    var samples by remember { mutableStateOf<List<VoiceProfile?>>(List(VOICE_ENROLL_STEPS.size) { null }) }
    var step by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }

    // ── 실시간 목소리 테스트 상태 ──
    var testing by remember { mutableStateOf(false) }
    var testErr by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf<VoiceTestReading?>(null) }
    var sensitivity by remember { mutableStateOf(VoiceMatchSensitivity.NORMAL) }

    fun startStep(i: Int) {
        if (recording) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        testing = false
        testErr = ""
        notice = ""
        step = i
        scope.launch {
            val s = app.voiceProfile.recordSample(seconds = 3.2f, withWakeTemplate = VOICE_ENROLL_STEPS[i].wake)
            if (s == null) {
                notice = app.voiceProfile.lastError.value.ifBlank { "발화가 너무 짧아요. 다시 말해 주세요." }
                return@launch
            }
            val next = samples.toMutableList()
            next[i] = s
            samples = next
            if (next.all { it != null }) {
                val merged = app.voiceProfile.saveSamples(next.filterNotNull())
                if (merged != null) {
                    notice = "5단계 학습 완료 · 목소리 프로필을 저장했어요 (평균 피치 ${String.format(Locale.US, "%.0f", merged.avgPitchHz)}Hz · 호출어 템플릿 ${merged.wakeTemplates.size}개)"
                    activity.toast("내 목소리 학습 완료 — 계정에 저장했어요")
                } else {
                    notice = app.voiceProfile.lastError.value.ifBlank { "저장에 실패했어요" }
                }
            } else {
                val nextEmpty = next.indexOfFirst { it == null }
                step = if (nextEmpty >= 0) nextEmpty else i
                notice = "${i + 1}단계 저장됨 · 다음: ${VOICE_ENROLL_STEPS[step].hint}"
            }
        }
    }

    // 실시간 목소리 테스트 루프 — testing 이 켜져 있는 동안만 마이크를 읽는다 (끄면 코루틴 취소로 마이크 닫힘)
    LaunchedEffect(testing, profile, sensitivity) {
        if (!testing) {
            reading = null
            return@LaunchedEffect
        }
        val p = profile
        if (p == null) {
            testing = false
            testErr = "먼저 위 5단계 학습으로 내 목소리를 등록해 주세요."
            return@LaunchedEffect
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            testing = false
            testErr = "마이크 권한이 없어 목소리 테스트를 할 수 없어요."
            return@LaunchedEffect
        }
        testErr = ""
        reading = null
        app.voiceProfile.liveTest(p, sensitivity) { r -> reading = r }
        testErr = app.voiceProfile.lastError.value
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        ClaudePageHeader(
            "내 목소리 학습 · 실시간 테스트",
            "NOX 가 내 목소리를 5단계로 직접 학습해 타인과 구분합니다. 녹음 원본은 저장·전송하지 않고 숫자 특징(피치 · 12밴드 스펙트럼 · 호출어 음향 시그니처)만 기기에 저장해요.",
            trailing = {
                Badge(
                    if (profile != null) "내 목소리 등록됨" else "미등록",
                    if (profile != null) NexusColors.Green else NexusColors.Amber,
                )
            },
        )

        // ── ① 5단계 가이드 학습 ──
        SectionCard(
            "① 5단계 가이드 학습 (${samples.count { it != null }}/${VOICE_ENROLL_STEPS.size}단계 완료)",
            "안내 문장을 또박또박 끝까지 읽어 주세요. 단계마다 3.2초 동안 녹음하며 음량 게이지(dB)를 보여 주고, 무음이거나 발화가 너무 짧으면 저장하지 않고 다시 말하도록 안내해요.",
        ) {
            // 단계 진행 표시 (누르면 그 단계로 이동해 다시 녹음)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                VOICE_ENROLL_STEPS.forEachIndexed { i, _ ->
                    val done = samples[i] != null
                    val current = i == step
                    Box(
                        Modifier.size(28.dp).clip(CircleShape)
                            .background(if (done) NexusColors.Green else if (current) NexusColors.Mist else NexusColors.Panel2)
                            .border(0.8.dp, if (current) NexusColors.Text else NexusColors.Hairline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (done) GlyphIcon(Glyph.CHECK, NexusColors.Bg, size = 14.dp) else Text(
                            "${i + 1}",
                            color = if (current) NexusColors.Bg else NexusColors.Dim,
                            fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    if (i != VOICE_ENROLL_STEPS.lastIndex) Box(Modifier.width(8.dp).height(1.dp).background(NexusColors.Hairline))
                }
            }
            Spacer(Modifier.height(10.dp))
            // 단계 선택 버튼 (한 단계씩 재녹음)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VOICE_ENROLL_STEPS.forEachIndexed { i, st ->
                    FilterChip(
                        selected = step == i,
                        onClick = { if (!recording && !testing) { step = i; notice = "" } },
                        label = { Text("${i + 1}. ${if (samples[i] != null) "완료 " else ""}${st.hint.take(12)}", fontSize = 11.5.sp) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            val cur = VOICE_ENROLL_STEPS[step]
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2)
                    .border(0.8.dp, NexusColors.Hairline, RoundedCornerShape(14.dp)).padding(14.dp),
            ) {
                Text("${step + 1}단계 · ${cur.hint}", color = NexusColors.Amber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("\"${cur.text}\"", color = NexusColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 25.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                if (samples[step] != null) {
                    Spacer(Modifier.height(4.dp))
                    Text("녹음됨 · 평균 피치 ${String.format(Locale.US, "%.0f", samples[step]!!.avgPitchHz)}Hz · 유효 프레임 ${samples[step]!!.frames}", color = NexusColors.Green, fontSize = 11.5.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }

            // 실시간 음량 게이지 (dB · RMS 바)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlyphIcon(Glyph.MIC, if (recording) NexusColors.Green else NexusColors.Dim, size = 14.dp)
                Text(
                    (if (recording) "듣는 중" else "마이크 대기") + " · ${liveDb.toInt()} dB",
                    color = if (recording) NexusColors.Text else NexusColors.Dim, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(5.dp))
            LinearProgressIndicator(
                progress = { if (recording || testing) liveLevel.coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                color = when {
                    !recording && !testing -> NexusColors.Mist
                    liveLevel < 0.15f -> NexusColors.Amber
                    else -> NexusColors.Green
                },
                trackColor = NexusColors.Panel2,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (recording) "지금 안내 문장을 말하고 있어요 — 글자가 다 지나갈 때까지 끝까지 말해 주세요."
                else "녹음을 누르면 3.2초 동안 안내 문장을 듣고 실시간 음량이 표시돼요.",
                color = NexusColors.Faint, fontSize = 11.sp, lineHeight = 15.5.sp,
            )

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ClaudeButton(
                    text = when {
                        recording -> "녹음 중…"
                        samples[step] != null -> "이 단계 다시 녹음 (${step + 1}/${VOICE_ENROLL_STEPS.size})"
                        else -> "녹음 (${step + 1}/${VOICE_ENROLL_STEPS.size}단계)"
                    },
                    onClick = { startStep(step) },
                    enabled = !recording && !testing,
                    primary = true, glyph = Glyph.MIC,
                )
                if (samples.any { it != null }) {
                    ClaudeButton("처음부터", {
                        samples = List(VOICE_ENROLL_STEPS.size) { null }
                        step = 0
                        notice = "녹음한 단계를 비웠어요"
                    }, enabled = !recording && !testing, compact = true, glyph = Glyph.REFRESH)
                }
                if (profile != null) {
                    ClaudeButton("등록 초기화", {
                        app.voiceProfile.clear()
                        samples = List(VOICE_ENROLL_STEPS.size) { null }
                        step = 0
                        testing = false
                        notice = "등록된 목소리를 지웠어요. 다시 5단계를 녹음해 주세요."
                        activity.toast("등록된 목소리를 초기화했어요")
                    }, enabled = !recording && !testing, compact = true, glyph = Glyph.TRASH)
                }
            }
            if (notice.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(notice, color = if (notice.contains("완료")) NexusColors.Green else NexusColors.Amber, fontSize = 12.sp, lineHeight = 17.sp)
            }
            if (lastError.isNotBlank() && !recording) {
                Spacer(Modifier.height(4.dp))
                Text(lastError, color = NexusColors.Amber, fontSize = 11.5.sp, lineHeight = 16.sp)
            }
            if (profile != null) {
                Spacer(Modifier.height(10.dp))
                Badge(
                    "등록됨 · 피치 ${String.format(Locale.US, "%.0f", profile!!.avgPitchHz)}Hz ±${String.format(Locale.US, "%.0f", profile!!.pitchStdHz)} · " +
                        "${profile!!.bands.size}밴드 · 호출어 템플릿 ${profile!!.wakeTemplates.size}개 · 프레임 ${profile!!.frames}",
                    NexusColors.Green,
                )
            }
        }

        // ── ② 실시간 목소리 테스트 ──
        SectionCard(
            "② 실시간 목소리 테스트",
            "버튼을 누르면 마이크 입력을 실시간으로 분석해 지금 말하는 목소리가 학습된 내 목소리와 얼마나 비슷한지(%) 보여 줘요. 다른 사람이 말해 보게 해서 변별력도 확인해 보세요.",
        ) {
            if (profile == null) {
                Text("먼저 위 ① 5단계 가이드 학습으로 내 목소리를 등록해 주세요.", color = NexusColors.Amber, fontSize = 12.5.sp)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton(
                        text = if (testing) "내 목소리 테스트 중지" else "내 목소리 테스트 시작",
                        onClick = {
                            if (!testing && recording) {
                                testErr = "지금은 녹음 중이에요. 녹음이 끝나면 시작해 주세요."
                            } else {
                                testing = !testing
                                testErr = ""
                            }
                        },
                        primary = !testing, glyph = if (testing) Glyph.STOP else Glyph.MIC,
                    )
                    if (testing) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(NexusColors.Green))
                            Text("분석 중 · ${liveDb.toInt()} dB", color = NexusColors.Green, fontSize = 11.5.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { if (testing) liveLevel.coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                    color = NexusColors.Mist, trackColor = NexusColors.Panel2,
                )
                Spacer(Modifier.height(10.dp))
                if (reading == null) {
                    Text(
                        if (testing) "이제 평소 목소리로 말해 보세요… (기준 ${sensitivity.label} ${sensitivity.thresholdPercent}% 이상)"
                        else "테스트를 시작하면 말하는 동안 일치율이 실시간으로 바뀌어요.",
                        color = NexusColors.Dim, fontSize = 12.5.sp, lineHeight = 17.5.sp,
                    )
                } else {
                    val r = reading!!
                    val color = if (r.matched) NexusColors.Green else NexusColors.Amber
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
                        Text("일치율 ${r.percent}%", color = color, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        Badge(if (r.matched) "내 목소리 · 통과" else "기준 미만", color)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { r.similarity.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                        color = color, trackColor = NexusColors.Panel2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "기준 ${sensitivity.label} ${sensitivity.thresholdPercent}% 이상 통과 · 화자 유사도 ${r.percent}%" +
                            (r.templateSimilarity?.let { " · 호출어 템플릿 ${(it * 100).toInt()}%" } ?: "") +
                            " · 유효 프레임 ${r.validFrames} · ${r.db.toInt()}dB",
                        color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp,
                    )
                }
                if (testErr.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(testErr, color = NexusColors.Amber, fontSize = 11.5.sp, lineHeight = 16.sp)
                }
            }
        }

        // ── 감도 선택 ──
        SectionCard("목소리 테스트 감도", "값이 높을수록 다른 사람을 거절하는 기준이 엄격해지고, 낮을수록 감기·조명 변화에도 잘 열려요.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceMatchSensitivity.entries.forEach { opt ->
                    FilterChip(
                        selected = sensitivity == opt,
                        onClick = { sensitivity = opt },
                        label = { Text("${opt.label} ${opt.thresholdPercent}%") },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("지금 설정: ${sensitivity.label} (${sensitivity.thresholdPercent}% 이상이면 내 목소리) — ${sensitivity.hint}", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp)
        }

        Spacer(Modifier.height(4.dp))
        Text(
            "개인정보: 녹음 원본은 저장하거나 외부로 보내지 않아요. 기기 안 voice_profile.json 에는 평균 피치·피치 표준편차·12밴드 스펙트럼·영교차율과 호출어 음향 시그니처(시간축 8구간 × 12밴드 숫자)만 저장되고, 로그인한 계정에는 암호화(E2E)된 채로 동기화됩니다.",
            color = NexusColors.Faint, fontSize = 11.sp, lineHeight = 15.5.sp, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
        )
        ClaudeButton("설정으로 돌아가기", { go(Screen.SETTINGS) }, compact = true, glyph = Glyph.BACK)
    }
}
