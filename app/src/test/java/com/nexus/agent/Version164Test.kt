package com.nexus.agent

import com.nexus.agent.face.FaceIdScan
import com.nexus.agent.face.faceCameraBinding
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.64 —
 * ① 카메라 프리뷰 숨김 모드: showPreview=false 면 PreviewView·Preview 유스케이스 없이 ImageAnalysis 전용 바인딩
 * ② Face ID 스타일 아이콘 상태 전이: SCANNING → NO_FACE/MISMATCH → UNLOCKED, 성공 체크 250ms 유지 후 잠금 해제
 * ③ FaceLockScreen 이 프리뷰·점수·막대바를 걷어내고 아이콘 + 최소 문구만 표시 · 폴백 버튼 유지
 * ④ 버전 64
 */
class Version164Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun uiSrc(name: String) = src("src/main/java/com/nexus/agent/ui/$name")
    private fun faceSrc(name: String) = src("src/main/java/com/nexus/agent/face/$name")

    // ─────────── ① 프리뷰 미표시 / ImageAnalysis 전용 분기 ───────────

    @Test fun showPreviewFalseBindsImageAnalysisOnly() {
        val hidden = faceCameraBinding(showPreview = false)
        assertFalse("showPreview=false 면 Preview 유스케이스를 쓰지 않는다", hidden.usePreview)
        assertTrue("showPreview=false 여도 ImageAnalysis 는 항상 바인딩한다", hidden.useImageAnalysis)

        val shown = faceCameraBinding(showPreview = true)
        assertTrue(shown.usePreview)
        assertTrue(shown.useImageAnalysis)

        val cam = uiSrc("FaceCamera.kt")
        // 세션·컴포저블 모두 showPreview 를 받고 기본값은 true(학습 화면 기존 동작 유지)
        assertTrue(cam.contains("showPreview: Boolean = true"))
        assertTrue(cam.contains("private val binding = faceCameraBinding(showPreview)"))
        assertTrue(cam.contains("fun bind(previewView: PreviewView? = null)"))
        // 프리뷰는 binding.usePreview 가 참이고 PreviewView 가 있을 때만 추가된다
        assertTrue(cam.contains("val pv = previewView?.takeIf { binding.usePreview }"))
        assertTrue(cam.contains("if (pv != null)"))
        assertTrue(cam.contains("useCases += preview"))
        // ImageAnalysis 는 조건 없이 항상 추가
        val analysisIdx = cam.indexOf("val a = ImageAnalysis.Builder()")
        val addAnalysisIdx = cam.indexOf("useCases += a")
        assertTrue(analysisIdx in 0 until addAnalysisIdx)
        assertTrue(cam.contains("p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, *useCases.toTypedArray())"))
        // 컴포저블: 프리뷰 모드에서만 PreviewView 생성, 숨김 모드는 0.dp 상자 + bind(null)
        assertTrue(cam.contains("if (binding.usePreview)"))
        assertTrue(cam.contains("PreviewView(ctx)"))
        assertTrue(cam.contains("session.bind(pv)"))
        assertTrue(cam.contains("session.bind(null)"))
        assertTrue(cam.contains("Box(Modifier.size(0.dp))"))
        assertTrue(cam.contains("val binding = remember(showPreview) { faceCameraBinding(showPreview) }"))
        // FaceCameraPreview 호출부: 잠금 화면은 프리뷰 숨김, 학습 화면은 프리뷰 표시
        val lock = uiSrc("FaceLockScreen.kt")
        assertTrue(lock.contains("showPreview = false"))
        assertTrue(uiSrc("FaceEnrollScreen.kt").contains("showPreview = true"))
    }

    // ─────────── ② Face ID 상태 전이 · 잠금 해제 동작 ───────────

    @Test fun faceIdPhaseTransitionsFollowTheScanFlow() {
        fun phase(
            hasProfile: Boolean = true,
            granted: Boolean = true,
            sampleSeen: Boolean = true,
            hasFace: Boolean = true,
            matched: Boolean = false,
            unlocked: Boolean = false,
        ) = FaceIdScan.phase(hasProfile, granted, sampleSeen, hasFace, matched, unlocked)

        // 미등록 → 권한 없음 → 워밍업 스캔 → 얼굴 없음 → 불일치 → 일치(성공 체크)
        assertEquals(FaceIdScan.Phase.NO_PROFILE, phase(hasProfile = false))
        assertEquals(FaceIdScan.Phase.NO_PERMISSION, phase(granted = false))
        assertEquals(FaceIdScan.Phase.SCANNING, phase(sampleSeen = false, hasFace = false))
        assertEquals(FaceIdScan.Phase.NO_FACE, phase(hasFace = false))
        assertEquals(FaceIdScan.Phase.MISMATCH, phase())
        assertEquals(FaceIdScan.Phase.UNLOCKED, phase(matched = true))
        assertEquals(FaceIdScan.Phase.UNLOCKED, phase(unlocked = true, matched = false, hasFace = false))
        // 미등록이면 다른 조건이 모두 참이어도 항상 미등록
        assertEquals(FaceIdScan.Phase.NO_PROFILE, phase(hasProfile = false, matched = true, unlocked = true))
        // 권한 없음이 스캔보다 우선
        assertEquals(FaceIdScan.Phase.NO_PERMISSION, phase(granted = false, sampleSeen = false, hasFace = false))

        // 최소 문구
        assertEquals("얼굴 확인 중", FaceIdScan.statusText(FaceIdScan.Phase.SCANNING))
        assertEquals("얼굴을 다시 비춰 주세요", FaceIdScan.statusText(FaceIdScan.Phase.NO_FACE))
        assertEquals("얼굴을 다시 비춰 주세요", FaceIdScan.statusText(FaceIdScan.Phase.MISMATCH))
        assertEquals("잠금 해제", FaceIdScan.statusText(FaceIdScan.Phase.UNLOCKED))
        assertTrue(FaceIdScan.statusText(FaceIdScan.Phase.NO_PROFILE).contains("등록된 얼굴이 없어"))
        assertTrue(FaceIdScan.statusText(FaceIdScan.Phase.NO_PERMISSION).contains("카메라 권한"))

        // 색 계열
        assertEquals(FaceIdScan.Tone.SUCCESS, FaceIdScan.tone(FaceIdScan.Phase.UNLOCKED))
        assertEquals(FaceIdScan.Tone.SCANNING, FaceIdScan.tone(FaceIdScan.Phase.SCANNING))
        assertEquals(FaceIdScan.Tone.WARN, FaceIdScan.tone(FaceIdScan.Phase.NO_FACE))
        assertEquals(FaceIdScan.Tone.WARN, FaceIdScan.tone(FaceIdScan.Phase.MISMATCH))
        assertEquals(FaceIdScan.Tone.IDLE, FaceIdScan.tone(FaceIdScan.Phase.NO_PROFILE))
        assertEquals(FaceIdScan.Tone.IDLE, FaceIdScan.tone(FaceIdScan.Phase.NO_PERMISSION))

        // 스캔 애니메이션은 스캔·얼굴 없음·불일치에서만
        assertFalse(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.UNLOCKED))
        assertFalse(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.NO_PROFILE))
        assertFalse(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.NO_PERMISSION))
        assertTrue(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.SCANNING))
        assertTrue(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.NO_FACE))
        assertTrue(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.MISMATCH))
    }

    @Test fun unlockHappensOnlyAfter250msSuccessCheck() {
        // 성공 체크 유지 시간은 약 250ms
        assertEquals(250L, FaceIdScan.SUCCESS_HOLD_MS)
        assertEquals(112, FaceIdScan.ICON_SIZE_DP)
        assertTrue(FaceIdScan.SWEEP_PERIOD_MS in 800..2500)
        assertTrue(FaceIdScan.PULSE_PERIOD_MS in 500..1600)

        // 잠금 해제 조건: 등록된 얼굴 + 일치 + 아직 해제 전
        assertTrue(FaceIdScan.shouldUnlock(hasProfile = true, matched = true, alreadyUnlocked = false))
        assertFalse("미등록이면 절대 해제하지 않는다", FaceIdScan.shouldUnlock(hasProfile = false, matched = true, alreadyUnlocked = false))
        assertFalse("불일치면 해제하지 않는다", FaceIdScan.shouldUnlock(hasProfile = true, matched = false, alreadyUnlocked = false))
        assertFalse("이미 해제했으면 다시 호출하지 않는다", FaceIdScan.shouldUnlock(hasProfile = true, matched = true, alreadyUnlocked = true))

        // 미등록 우회: 등록된 얼굴이 없을 때만, 한 번만
        assertTrue(FaceIdScan.shouldBypassWithoutProfile(hasProfile = false, alreadyUnlocked = false))
        assertFalse(FaceIdScan.shouldBypassWithoutProfile(hasProfile = false, alreadyUnlocked = true))
        assertFalse(FaceIdScan.shouldBypassWithoutProfile(hasProfile = true, alreadyUnlocked = false))

        // 잠금 화면 시뮬레이션: 워밍업 → 다른 얼굴 → 내 얼굴 일치 → 250ms 뒤 해제
        var unlocked = false
        var unlockedAt = -1L
        fun tick(nowMs: Long, seen: Boolean, hasFace: Boolean, matched: Boolean) {
            val p = FaceIdScan.phase(true, true, seen, hasFace, matched, unlocked)
            if (!unlocked && FaceIdScan.shouldUnlock(true, matched, unlocked)) {
                unlocked = true
                unlockedAt = nowMs + FaceIdScan.SUCCESS_HOLD_MS
                assertEquals(FaceIdScan.Phase.UNLOCKED, p)
            }
        }
        tick(0L, seen = false, hasFace = false, matched = false)
        assertFalse(unlocked)
        assertEquals(FaceIdScan.Phase.SCANNING, FaceIdScan.phase(true, true, false, false, false, unlocked))
        tick(100L, seen = true, hasFace = false, matched = false)
        assertEquals(FaceIdScan.Phase.NO_FACE, FaceIdScan.phase(true, true, true, false, false, unlocked))
        tick(200L, seen = true, hasFace = true, matched = false)
        assertFalse(unlocked)
        assertEquals(FaceIdScan.Phase.MISMATCH, FaceIdScan.phase(true, true, true, true, false, unlocked))
        tick(300L, seen = true, hasFace = true, matched = true)
        assertTrue(unlocked)
        assertEquals("성공 체크 250ms 뒤 해제", 550L, unlockedAt)
        // 해제된 뒤에는 다시 호출하지 않는다
        tick(600L, seen = true, hasFace = true, matched = true)
        assertEquals(550L, unlockedAt)
    }

    // ─────────── ③ Face ID 스타일 아이콘 UI · 프리뷰 제거 ───────────

    @Test
    fun lockScreenShowsOnlyFaceIdStyleIconWithoutPreviewOrScoreBars() {
        val lock = uiSrc("FaceLockScreen.kt")
        // 큰 카메라 프리뷰 박스 · 가이드 타원 · 점수 막대바 제거
        assertFalse("잠금 화면에 카메라 프리뷰 크기 박스가 없어야 한다", lock.contains("aspectRatio(0.82f)"))
        assertFalse("잠금 화면에 실시간 점수 막대바가 없어야 한다", lock.contains("LinearProgressIndicator"))
        assertFalse("잠금 화면에 일치 % 점수 문구가 없어야 한다", lock.contains("match.percent"))
        assertEquals("잠금 화면에는 가이드 타원 정의만 남고 호출은 없다", 1, Regex("FaceGuideOverlay\\(").findAll(lock).count())

        // Face ID 스타일 아이콘: 브래킷 4모서리 + 얼굴(눈·미소) + 회전 스캔 링 + 초록 체크
        assertTrue(lock.contains("internal fun FaceIdIcon(phase: FaceIdScan.Phase, modifier: Modifier = Modifier)"))
        assertTrue(lock.contains("FaceIdIcon(phase = phase)"))
        assertTrue(lock.contains("rememberInfiniteTransition(label = \"faceIdScan\")"))
        assertTrue(lock.contains("FaceIdScan.SWEEP_PERIOD_MS"))
        assertTrue(lock.contains("FaceIdScan.PULSE_PERIOD_MS"))
        assertTrue(lock.contains("for (deg in listOf(0f, 90f, 180f, 270f))"))
        assertTrue(lock.contains("quadraticTo("))
        assertTrue(lock.contains("StrokeCap.Round"))
        assertTrue(lock.contains("// 미소"))
        assertTrue(lock.contains("// 성공 체크"))
        assertTrue(lock.contains("animateColorAsState"))
        assertTrue(lock.contains("animateFloatAsState"))
        assertTrue(lock.contains("NexusColors.Green"))

        // 아이콘만 + 상태 최소 문구
        assertTrue(lock.contains("FaceIdScan.statusText(phase)"))
        assertTrue(lock.contains("FaceIdScan.phase("))
        assertTrue(lock.contains("sampleSeen = sampleSeen"))
        assertTrue(lock.contains("val statusColor = when (FaceIdScan.tone(phase))"))

        // 성공 체크 표시 후 250ms 유지하고 onUnlocked() 호출
        assertTrue(lock.contains("import kotlinx.coroutines.delay"))
        assertTrue(lock.contains("delay(FaceIdScan.SUCCESS_HOLD_MS)"))
        assertTrue(lock.contains("onUnlocked()"))
        assertTrue(lock.contains("FaceIdScan.shouldUnlock(profile != null, match.matched, unlockedSent)"))
        assertTrue(lock.contains("FaceIdScan.shouldBypassWithoutProfile(profile != null, unlockedSent)"))
        // 카메라는 프리뷰 없이 조용히 분석
        assertTrue(lock.contains("FaceCameraPreview("))
        assertTrue(lock.contains("showPreview = false"))

        // 폴백 버튼·기존 안전장치 유지
        assertTrue(lock.contains("BiometricLock.prompt("))
        assertTrue(lock.contains("기기 생체인증·화면 잠금으로 열기"))
        assertTrue(lock.contains("긴급 잠금 해제"))
        assertTrue(lock.contains("등록된 얼굴이 없으면"))
        assertTrue(lock.contains("카메라 권한 허용"))

        // 학습 화면(5컷)은 기존처럼 프리뷰 보며 촬영 + 가이드 타원 유지
        val enroll = uiSrc("FaceEnrollScreen.kt")
        assertTrue(enroll.contains("FaceGuideOverlay("))
        assertTrue(enroll.contains("showPreview = true"))
        assertTrue(uiSrc("FaceLockScreen.kt").contains("internal fun FaceGuideOverlay("))

        // 순수 상태 기계는 Android 의존 없는 face 패키지에 있다
        val pure = faceSrc("FaceIdScan.kt")
        for (banned in listOf("import android", "import androidx")) {
            assertFalse("FaceIdScan 은 순수 Kotlin 이어야 한다", pure.contains(banned))
        }
    }

    // ─────────── ④ 버전 64 ───────────

    @Test fun versionIs164() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=123"))
        assertTrue(props.contains("versionName=1.0.123"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.64"))
        assertTrue(readme.contains("Version164Test.kt"))
    }
}
