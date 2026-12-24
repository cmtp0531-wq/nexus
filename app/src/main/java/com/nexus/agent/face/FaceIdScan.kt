package com.nexus.agent.face

/**
 * NOX 1.0.64 — Face ID 스타일 잠금 아이콘의 상태 전이·문구·카메라 바인딩 순수 로직.
 *  - 잠금 화면은 카메라 프리뷰 없이 아이콘만 보여 주고, 아이콘 상태는 이 상태 기계가 정한다.
 *  - 인식 성공(초록 체크)을 [SUCCESS_HOLD_MS] 동안 보여 준 뒤 잠금 해제를 호출한다.
 */
object FaceIdScan {
    /** 인식 성공 체크 표시를 보여 준 뒤 실제 잠금 해제로 넘어가기까지의 시간(ms) */
    const val SUCCESS_HOLD_MS = 250L

    /** 잠금 화면 중앙 Face ID 스타일 아이콘 크기(dp) */
    const val ICON_SIZE_DP = 112

    /** 스캔 링이 한 바퀴 도는 주기(ms) */
    const val SWEEP_PERIOD_MS = 1400

    /** 스캔 중 아이콘·링이 은은하게 숨쉬는 펄스 주기(ms) */
    const val PULSE_PERIOD_MS = 900

    enum class Phase { SCANNING, NO_FACE, MISMATCH, UNLOCKED, NO_PROFILE, NO_PERMISSION }

    /** 아이콘·문구 색 계열 */
    enum class Tone { IDLE, SCANNING, WARN, SUCCESS }

    /**
     * 현재 잠금 화면 상태.
     * @param hasProfile 학습된 얼굴 프로필이 있는지
     * @param granted 전면 카메라 권한이 있는지
     * @param sampleSeen 카메라 분석 콜백이 한 번이라도 왔는지 (초기 워밍업 = SCANNING)
     * @param hasFace 이번 프레임에서 얼굴이 잡혔는지
     * @param matched 학습한 내 얼굴과 일치했는지
     * @param unlocked 이미 잠금 해제(성공 체크 표시 포함)로 넘어갔는지
     */
    fun phase(
        hasProfile: Boolean,
        granted: Boolean,
        sampleSeen: Boolean,
        hasFace: Boolean,
        matched: Boolean,
        unlocked: Boolean,
    ): Phase = when {
        !hasProfile -> Phase.NO_PROFILE
        !granted -> Phase.NO_PERMISSION
        unlocked || matched -> Phase.UNLOCKED
        !sampleSeen -> Phase.SCANNING
        !hasFace -> Phase.NO_FACE
        else -> Phase.MISMATCH
    }

    /** 하단 최소 상태 문구 */
    fun statusText(phase: Phase): String = when (phase) {
        Phase.SCANNING -> "얼굴 확인 중"
        Phase.NO_FACE, Phase.MISMATCH -> "얼굴을 다시 비춰 주세요"
        Phase.UNLOCKED -> "잠금 해제"
        Phase.NO_PROFILE -> "등록된 얼굴이 없어 잠금을 건너뛰어요"
        Phase.NO_PERMISSION -> "카메라 권한을 허용해 주세요"
    }

    fun tone(phase: Phase): Tone = when (phase) {
        Phase.UNLOCKED -> Tone.SUCCESS
        Phase.SCANNING -> Tone.SCANNING
        Phase.NO_FACE, Phase.MISMATCH -> Tone.WARN
        Phase.NO_PROFILE, Phase.NO_PERMISSION -> Tone.IDLE
    }

    /** 스캔 링·펄스 애니메이션을 돌릴지 (성공·권한 없음·미등록이면 멈춘다) */
    fun showsScanAnimation(phase: Phase): Boolean =
        phase == Phase.SCANNING || phase == Phase.NO_FACE || phase == Phase.MISMATCH

    /** 일치 판정 시 잠금 해제를 호출해야 하는지 — 미등록이거나 이미 해제 중이면 절대 아니다 */
    fun shouldUnlock(hasProfile: Boolean, matched: Boolean, alreadyUnlocked: Boolean): Boolean =
        hasProfile && matched && !alreadyUnlocked

    /** 등록된 얼굴이 없는 잠금 화면은 즉시 통과시켜 가두지 않는다 */
    fun shouldBypassWithoutProfile(hasProfile: Boolean, alreadyUnlocked: Boolean): Boolean =
        !hasProfile && !alreadyUnlocked
}

/** 카메라 유스케이스 바인딩 계획 */
data class FaceCameraBinding(val usePreview: Boolean, val useImageAnalysis: Boolean)

/**
 * 1.0.64 — showPreview=false(잠금 화면)면 Preview 유스케이스를 아예 만들지 않고 ImageAnalysis만 바인딩한다.
 * 학습 화면(showPreview=true)은 기존처럼 프리뷰 + 분석을 함께 쓴다.
 */
fun faceCameraBinding(showPreview: Boolean): FaceCameraBinding =
    FaceCameraBinding(usePreview = showPreview, useImageAnalysis = true)
