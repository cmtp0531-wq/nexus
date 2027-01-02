package com.nexus.agent.gaze

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 1.0.128 — `fr4gout/glide` 디자인 언어의 액체 유리 마우스 커서 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  - ① 5가지 재질([CursorMaterial]): 유리(GLASS · 기본) / 메탈(METAL) / 잉크(INK) / 클레이(CLAY · 색 팔레트) /
 *       고대비(HIGH_CONTRAST · 배경 밝기로 자동 반전).
 *  - ② 행동별 모양([CursorShape]): 화살표(ARROW) / I-빔(TEXT) / 손바닥·그랩(HAND) / 돋보기(ZOOM) / 회전·호흡 링(LOADING).
 *  - ③ 탄성·스트레치([CursorFeel]): 깔끔(CRISP) / 부드럽게(SMOOTH · 기본) / 액체(LIQUID).
 *       빠르게 움직일 때 이동 방향으로 살짝 늘어나고(stretch & lean) 착지 순간 정확히 (x, y) 좌표에 꽂힌다.
 *       지연 없음(cursorNoDelay)이면 즉시 (x, y) — 모양만 살짝 액체 변형.
 *  - ④ 크기 50%~300% · 작은 상태 배지(TEXT 입력 중 · 복사/붙여넣기 · 스크롤 구슬).
 *  - ⑤ 유리 굴절: 화면 공유 스트림의 최신 저해상도 프레임이 살아 있으면 커서 주변 패치를 살짝 굽혀(볼록 렌즈)
 *       보여 주고, 없으면 가벼운 프레넬 유리 폴백(렉 0).
 *
 * 여기의 모든 수식은 순수 함수라 JVM 단위 테스트에서 그대로 검증한다.
 */
enum class CursorMaterial(val id: String, val label: String) {
    GLASS("glass", "유리"),
    METAL("metal", "메탈"),
    INK("ink", "잉크"),
    CLAY("clay", "클레이"),
    HIGH_CONTRAST("high_contrast", "고대비");

    companion object {
        val ORDER: List<CursorMaterial> = listOf(GLASS, METAL, INK, CLAY, HIGH_CONTRAST)
        val DEFAULT: CursorMaterial = GLASS

        fun fromId(raw: String?): CursorMaterial {
            val t = raw?.trim()?.lowercase().orEmpty()
            return ORDER.firstOrNull { it.id == t } ?: DEFAULT
        }
    }
}

/** 1.0.128 — 행동별 커서 모양 */
enum class CursorShape(val id: String, val label: String) {
    ARROW("arrow", "화살표"),
    TEXT("text", "텍스트"),
    HAND("hand", "손바닥"),
    ZOOM("zoom", "돋보기"),
    LOADING("loading", "대기 링");

    companion object {
        val ORDER: List<CursorShape> = listOf(ARROW, TEXT, HAND, ZOOM, LOADING)
    }
}

/** 1.0.128 — 커서 우하단 미니 상태 배지 (Canvas 벡터 · 이모티콘 0) */
enum class CursorBadge { NONE, TEXT_INPUT, PASTE, SCROLL_UP, SCROLL_DOWN }

/**
 * 1.0.128 — 탄성 느낌 3단계.
 * [stretchGain] · [maxStretch] 는 이동 속도에 따른 늘어남(stretch)의 세기, [glideMs] 는 클릭 커서가 미끄러져 도착하는 시간.
 */
enum class CursorFeel(val id: String, val label: String, val stretchGain: Float, val maxStretch: Float, val glideMs: Int) {
    CRISP("crisp", "깔끔", 0.06f, 0.08f, 110),
    SMOOTH("smooth", "부드럽게", 0.18f, 0.22f, 170),
    LIQUID("liquid", "액체", 0.34f, 0.38f, 230);

    companion object {
        val ORDER: List<CursorFeel> = listOf(CRISP, SMOOTH, LIQUID)
        val DEFAULT: CursorFeel = SMOOTH

        fun fromId(raw: String?): CursorFeel {
            val t = raw?.trim()?.lowercase().orEmpty()
            return ORDER.firstOrNull { it.id == t } ?: DEFAULT
        }
    }
}

/** 1.0.128 — 설정에서 읽어 온 커서 스타일 한 묶음 */
data class CursorStyle(
    val material: CursorMaterial = CursorMaterial.DEFAULT,
    val feel: CursorFeel = CursorFeel.DEFAULT,
    val scale: Float = CursorGlide.SCALE_DEFAULT,
    val noDelay: Boolean = false,
    val clayColor: Int = CursorGlide.CLAY_COLOR_DEFAULT_ARGB,
)

object CursorGlide {
    // ── 크기 ──
    const val SCALE_MIN = 0.5f
    const val SCALE_MAX = 3.0f
    const val SCALE_DEFAULT = 1.0f

    // ── 클레이 색 팔레트 ──
    const val CLAY_COLOR_DEFAULT = "#D9D3CC"
    val CLAY_COLOR_DEFAULT_ARGB: Int = 0xFFD9D3CC.toInt()
    /** 설정 화면에 깔끔하게 늘어놓는 클레이 스와치 (기본 · 파스텔 5종) */
    val CLAY_SWATCHES: List<String> = listOf("#D9D3CC", "#D9A7A0", "#A9C1A0", "#A3B4D4", "#D9C48F", "#B9A7D4")

    // ── 모션 ──
    /** 이 속도(px/s)에서 스트레치가 최대에 닿는다 */
    const val STRETCH_MAX_SPEED_PX_S = 2400f
    /** 늘어날 때 직교 방향으로 줄어드는 비율 (부피 보존 느낌) */
    const val STRETCH_CROSS_SHRINK = 0.55f
    /** 클릭 순간 아주 작은 액체 눌림 */
    const val PRESS_SQUASH = 0.06f

    // ── 대기 링(LOADING) ──
    const val LOADING_PERIOD_MS = 1400L
    const val LOADING_ALPHA_PERIOD_MS = 1200L
    /** 고정 60fps 폭주 금지 — 대기 링은 20fps(50ms) 로만 다시 그린다 */
    const val LOADING_TICK_MS = 50L

    // ── 스크롤 구슬 ──
    const val SCROLL_BEAD_TRAVEL_DP = 12f
    const val SCROLL_BEAD_PERIOD_MS = 600L

    // ── 유리 굴절 렌즈 ──
    /** 볼록 렌즈 중심 확대율(0.32 = 중심이 32% 커 보임) */
    const val LENS_STRENGTH = 0.32f
    /** 이보다 오래된 화면 프레임은 굴절에 쓰지 않는다 */
    const val LENS_FRAME_MAX_AGE_MS = 1_500L
    /** 고대비 자동 반전 기준 밝기 (0~1 · 이보다 어두우면 밝은 커서) */
    const val HIGH_CONTRAST_LUMINANCE_SPLIT = 0.5f
    /** 오버레이 화면 px 대비 샘플 링 비율 (커서 주변 밝기 표본 반지름) */
    const val BRIGHTNESS_SAMPLE_RADIUS_DP = 14f

    /** 1.0.128 — Actions Hub 설정 키 (Settings.kt 와 단위 테스트가 함께 본다) */
    val SETTING_KEYS: List<String> = listOf(
        "cursor_material", "cursor_feel", "cursor_scale", "cursor_no_delay", "cursor_clay_color",
    )

    /** 1.0.128 — 화면 조작 작업(모델 대기·생각 중) 표시 — true 면 화살표가 은은한 회전·호흡 링(LOADING)으로 바뀐다 */
    @Volatile
    var agentBusy: Boolean = false

    // ── 화살표 포인터 실루엣 (기준 좌표 · hotspot = (0,0) · 단위 dp · 11.7 x 19.0) ──
    internal val ARROW_X = floatArrayOf(0f, 0f, 4.15f, 7.0f, 9.3f, 6.55f, 11.7f)
    internal val ARROW_Y = floatArrayOf(0f, 16.9f, 13.0f, 19.0f, 17.85f, 12.1f, 12.1f)

    /** 화살표 꼭짓점 둥근 반지름 (dp) */
    const val ARROW_CORNER_RADIUS_DP = 1.8f
    /** 화살표 포인터 폭·높이 (dp) */
    const val ARROW_WIDTH_DP = 11.7f
    const val ARROW_HEIGHT_DP = 19.0f

    // ── 모양별 시각 중심 (hotspot 기준 · dp) — 응시 진행률 링·대기 링·라벨이 커서 한가운데를 감싸게 ──
    fun shapeCenterX(shape: CursorShape): Float = when (shape) {
        CursorShape.ARROW -> 5.85f
        CursorShape.TEXT -> 0f
        CursorShape.HAND -> -0.8f
        CursorShape.ZOOM -> 0.6f
        CursorShape.LOADING -> 0f
    }

    fun shapeCenterY(shape: CursorShape): Float = when (shape) {
        CursorShape.ARROW -> 9.2f
        CursorShape.TEXT -> 0f
        CursorShape.HAND -> 1.2f
        CursorShape.ZOOM -> 0.6f
        CursorShape.LOADING -> 0f
    }

    // ─────────── 정리·클램프 (순수) ───────────

    fun clampScale(v: Float): Float =
        if (v.isNaN() || v.isInfinite()) SCALE_DEFAULT else v.coerceIn(SCALE_MIN, SCALE_MAX)

    fun cleanMaterialId(v: String?): String = CursorMaterial.fromId(v).id

    fun cleanFeelId(v: String?): String = CursorFeel.fromId(v).id

    /** "#RRGGBB" 만 허용하고 아니면 기본 클레이 색으로 되돌린다 */
    fun cleanClayColor(v: String?): String {
        val t = v?.trim()?.uppercase().orEmpty()
        val ok = t.length == 7 && t[0] == '#' && t.substring(1).all { it in '0'..'9' || it in 'A'..'F' }
        return if (ok) t else CLAY_COLOR_DEFAULT
    }

    fun parseClayColor(hex: String): Int {
        val rgb = cleanClayColor(hex).substring(1).toLong(16).toInt()
        return (0xFF shl 24) or (rgb and 0xFFFFFF)
    }

    // ─────────── 행동 → 모양·배지 (순수) ───────────

    /**
     * 화면 조작 동작(kind) 문자열을 Glide 커서 모양으로 바꾼다.
     * type / paste_text / 입력창 포커스 → TEXT · drag / scroll / 끌어당기기 → HAND ·
     * zoom / pinch / 이미지 탐색 → ZOOM · loading / thinking → LOADING · 나머지(click · tap · long_click) → ARROW.
     */
    fun shapeForKind(kind: String?): CursorShape = when (kind?.trim()?.lowercase()) {
        "type", "text", "paste", "paste_text", "input", "focus", "set_text" -> CursorShape.TEXT
        "drag", "grab", "move", "scroll", "swipe", "hand" -> CursorShape.HAND
        "zoom", "pinch", "image", "magnify" -> CursorShape.ZOOM
        "loading", "thinking", "wait", "busy" -> CursorShape.LOADING
        else -> CursorShape.ARROW
    }

    /** kind·라벨에서 커서 우하단 미니 배지를 고른다 (입력 중 · 붙여넣기 · 스크롤 구슬) */
    fun badgeForKind(kind: String?, label: String = ""): CursorBadge = when (kind?.trim()?.lowercase()) {
        "paste", "paste_text" -> CursorBadge.PASTE
        "type", "text", "input", "focus", "set_text" -> CursorBadge.TEXT_INPUT
        "scroll" -> if (label.contains("↑") || label.contains("←")) CursorBadge.SCROLL_UP else CursorBadge.SCROLL_DOWN
        else -> CursorBadge.NONE
    }

    // ─────────── 모션 수식 (순수) ───────────

    /**
     * 이동 속도(px/s) → 스트레치 양(0..maxStretch).
     * 지연 없음(noDelay)이면 방향성 늘어남 없이 즉시 (x, y) 에 꽂힌다.
     */
    fun stretchFor(speedPxPerSec: Float, feel: CursorFeel, noDelay: Boolean): Float {
        if (noDelay) return 0f
        if (!speedPxPerSec.isFinite() || speedPxPerSec <= 0f) return 0f
        val t = (speedPxPerSec / STRETCH_MAX_SPEED_PX_S).coerceIn(0f, 1f)
        return (t * feel.stretchGain).coerceIn(0f, feel.maxStretch)
    }

    fun stretchScaleX(stretch: Float): Float = 1f + stretch.coerceAtLeast(0f)

    fun stretchScaleY(stretch: Float): Float = (1f - stretch.coerceAtLeast(0f) * STRETCH_CROSS_SHRINK).coerceAtLeast(0.5f)

    /** 이동 방향 각도(도) — 캔버스를 이 각도로 돌려 늘어남이 진행 방향을 향하게 한다. 거의 정지면 0 */
    fun leanDegrees(vx: Float, vy: Float): Float {
        if (!vx.isFinite() || !vy.isFinite()) return 0f
        if (hypot(vx, vy) < 1f) return 0f
        return Math.toDegrees(atan2(vy.toDouble(), vx.toDouble())).toFloat()
    }

    /** 미끄러져 도착하는 3차 이징 (t 0→1 · 0→1 · 끝에서 속도 0으로 정확히 착지) */
    fun glideProgress(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val inv = 1f - x
        return 1f - inv * inv * inv
    }

    /** 액체(LIQUID) 착지 뒤 아주 작은 감쇠 진동 (0→0) */
    fun settleBounce(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return sin(x * Math.PI * 2.0).toFloat() * (1f - x) * 0.12f
    }

    /** 클릭 눌림 시 액체 눌림 정도 (noDelay 여도 모양만 살짝 변형) */
    fun pressSquash(pressed: Boolean): Float = if (pressed) PRESS_SQUASH else 0f

    // ─────────── 유리 굴절 렌즈 (순수) ───────────

    /**
     * 볼록 렌즈 굴절: 커서 중심에서의 화면 오프셋 (dx, dy) 를 샘플링할 원본 좌표로 바꾼다.
     * 중심은 (1 + strength) 배 커 보이고 가장자리(반지름 도달)에서는 그대로다 — 원형으로 매끄럽게 이어진다.
     */
    fun refract(dxD: Float, dyD: Float, radius: Float, strength: Float = LENS_STRENGTH): FloatArray {
        if (radius <= 0f || !dxD.isFinite() || !dyD.isFinite()) return floatArrayOf(dxD, dyD)
        val r = hypot(dxD, dyD) / radius
        if (r <= 0f) return floatArrayOf(0f, 0f)
        val clamped = r.coerceAtMost(1f)
        val k = 1f + strength * (1f - clamped * clamped)
        return floatArrayOf(dxD * k, dyD * k)
    }

    // ─────────── 대기 링 · 스크롤 구슬 · 배지 (순수) ───────────

    /** 대기 링 회전 각도(도) — periodMs 마다 한 바퀴 (고정 60fps 폭주 금지) */
    fun loadingAngle(timeMs: Long, periodMs: Long = LOADING_PERIOD_MS): Float {
        val p = if (periodMs <= 0L) LOADING_PERIOD_MS else periodMs
        val m = ((timeMs % p) + p) % p
        return m.toFloat() / p.toFloat() * 360f
    }

    /** 대기 링 호흡 알파(0.1~1.0) */
    fun loadingAlpha(timeMs: Long, periodMs: Long = LOADING_ALPHA_PERIOD_MS): Float {
        val p = if (periodMs <= 0L) LOADING_ALPHA_PERIOD_MS else periodMs
        val m = ((timeMs % p) + p) % p
        val phase = m.toFloat() / p.toFloat() * 2f * Math.PI.toFloat()
        return (0.55f + 0.45f * sin(phase)).coerceIn(0.1f, 1f)
    }

    /** 스크롤 구슬 위치(dp · -12 ~ +12) — progress 0→1 로 굴러간다 */
    fun scrollBeadOffsetDp(progress: Float): Float {
        val t = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)
        return -SCROLL_BEAD_TRAVEL_DP + 2f * SCROLL_BEAD_TRAVEL_DP * t
    }

    /** 스크롤 구슬의 현재 진행률(0..1) — 시간만으로 굴러가는 순수 계산 (배지가 살아 있는 동안만 호출) */
    fun scrollBeadProgress(timeMs: Long, periodMs: Long = SCROLL_BEAD_PERIOD_MS): Float {
        val p = if (periodMs <= 0L) SCROLL_BEAD_PERIOD_MS else periodMs
        val m = ((timeMs % p) + p) % p
        return m.toFloat() / p.toFloat()
    }

    // ─────────── 고대비 자동 반전 (순수) ───────────

    fun luminance(color: Int): Float {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    }

    /** 커서 주변 표본 픽셀들의 평균 밝기 (투명 픽셀 제외 · 표본이 없으면 0) */
    fun averageLuminance(pixels: IntArray?, count: Int = pixels?.size ?: 0): Float {
        if (pixels == null || count <= 0) return 0f
        var sum = 0f
        var n = 0
        val lim = minOf(count, pixels.size)
        for (i in 0 until lim) {
            val c = pixels[i]
            if (((c ushr 24) and 0xFF) < 24) continue
            sum += luminance(c)
            n++
        }
        return if (n == 0) 0f else sum / n
    }

    /** 배경이 어두우면(true) 밝은 커서 + 검은 테두리로 반전 */
    fun contrastInverted(bgLuminance: Float): Boolean = bgLuminance < HIGH_CONTRAST_LUMINANCE_SPLIT

    /** 모델 대기·생각 중에는 화살표 대신 은은한 회전·호흡 링(LOADING) */
    fun effectiveShape(base: CursorShape, agentBusy: Boolean): CursorShape =
        if (base == CursorShape.ARROW && agentBusy) CursorShape.LOADING else base
}
