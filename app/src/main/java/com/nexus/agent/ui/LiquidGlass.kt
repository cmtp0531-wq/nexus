package com.nexus.agent.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 1.0.103 — Apple Liquid Glass (iOS 26) 디자인 시스템.
 * 1.0.106 — 완전 무채색(흑·백·실버) Clear Water Glass + 체감형 액체 스프링 모션.
 *   컬러(파랑·보라·시안·로즈·라일락) 전면 제거 — 투명 물 유리·물 표면 장력 림·무채색 수면 광원만 남긴다.
 *
 * 순수 Compose/Android API 만으로 만든 토큰·모디파이어·컴포넌트 모음.
 *  - [LiquidGlassTokens] · [LiquidGlassPalette] : 무채색 캔버스 · 초투명 유리 틴트 · 실버/화이트/그라파이트 액센트
 *  - [AmbientBackdrop] : 무채색 수면 광원(white/silver caustic mist) 3개가 천천히 드리프트 (busy 일 때만 밝아짐 · Reduce Motion 정적)
 *  - [liquidGlass] : 물 표면 장력 림(meniscus 0.48 → 0.10 → 0.28) + 안쪽 유리 광택 + 초투명 서피스
 *  - [liquidPress] : 누르면 물방울 스쿼시(scaleX 1.03 / scaleY 0.91) → LowBouncy 스프링 오버슈트 복원
 *  - [composerBeam] : 작업 중일 때만 테두리를 따라 360° 회전하는 화이트-실버 광택 빔 (평상시 얇은 헤어라인)
 *  - [ThinkingShimmerText] : 좌→우 쉬머 + 맥동하는 원형 인디케이터
 *  - [messageEnterMotion] : 새 말풍선 페이드 + 22dp→0 상승 + 0.94→1 LowBouncy 스프링 등장
 *
 * 주의: RenderEffect 블러([backdropBlur])는 **배경 전용 빈 레이어**에만 건다.
 *      글자가 들어가는 컨테이너에 직접 걸면 글자까지 블러되므로 절대 금지 —
 *      글자 레이어는 [liquidGlass] 의 반투명 스크림으로 분리한다.
 */
object LiquidGlassTokens {
    // ── 1.0.106 — 무채색(Achromatic) 캔버스: 오직 흑·백·그레이·실버 ──
    /** 1.0.113 — 가독성 복구: 깊은 차콜 캔버스(#141416) · 카드(#1F1F23). 배경을 낮춰 글자 대비를 확보한다 */
    val DARK_CANVAS = Color(0xFF141416)
    val DARK_ELEVATED = Color(0xFF1F1F23)
    /** 1.0.106 — 초투명 유리 틴트의 베이스는 순수 화이트(알파로만 농도를 낸다) */
    val DARK_GLASS_BASE = Color(0xFFFFFFFF)
    const val DARK_GLASS_TINT_ALPHA = 0.10f
    val DARK_GLASS_TINT = DARK_GLASS_BASE.copy(alpha = DARK_GLASS_TINT_ALPHA)
    /** 1.0.110 — 떠 있는 유리(상단바·컴포저·원형 버튼) 다크 틴트 알파 (0.04~0.08) — 흰 안개를 걷어내고 굴절된 뒷배경이 주인공이 된다 */
    const val DARK_GLASS_FLOATING_ALPHA = 0.06f
    /** 1.0.106 — 사용자 말풍선 다크 유리 베이스 알파 */
    const val DARK_GLASS_BUBBLE_ALPHA = 0.06f

    // ── Text ──
    /**
     * 1.0.113 — 글씨가 배경에 묻히던 저대비 회색 수리 (사용자: "글씨 제대로 안보이는것도 많아"):
     *  본문 #ECECF0 · 보조 #C8C8D0 · muted #BEBEC8 · 캡션 #9C9CA6 — 모두 #1F1F23 카드 위 WCAG AA 4.5:1 이상
     */
    val TEXT_PRIMARY = Color(0xFFECECF0)
    val DARK_TEXT_SECONDARY = Color(0xFFC8C8D0)
    val DARK_TEXT_DIM = Color(0xFFBEBEC8)
    val DARK_TEXT_FAINT = Color(0xFF9C9CA6)
    /** 1.0.113 — 유리 표면 위 보조 텍스트도 읽히도록 최소 0.70 이상 유지 */
    const val TEXT_SECONDARY_ALPHA = 0.86f
    const val TEXT_DIM_ALPHA = 0.72f
    const val TEXT_FAINT_ALPHA = 0.58f
    /** 1.0.111 — 과한 흰 구분선(0.11) 대신 은은한 헤어라인 White 0.08 */
    const val HAIRLINE_ALPHA = 0.08f
    val HAIRLINE = Color.White.copy(alpha = HAIRLINE_ALPHA)

    // ── Accents — 1.0.106 무채색(실버·화이트·그라파이트)으로 통일. 프로퍼티 이름은 하위호환 유지 ──
    val APPLE_BLUE = Color(0xFFE5E5E7)
    val SOFT_LILAC = Color(0xFFC7C7CC)
    val AMBIENT_VIOLET = Color(0xFF8E8E93)
    val CYAN = Color(0xFFAEAEB2)
    val ROSE = Color(0xFFD1D1D6)

    // ── Light mode (clean studio) ──
    /** 1.0.113 — 라이트 모드 선명한 대비: 배경 #F4F4F6 · 카드 #FFFFFF · 본문 #1C1C1E · 보조 #4A4A52 · 캡션 #686870 */
    val LIGHT_CANVAS = Color(0xFFF4F4F6)
    val LIGHT_TEXT = Color(0xFF1C1C1E)
    val LIGHT_TEXT_SECONDARY = Color(0xFF4A4A52)
    val LIGHT_TEXT_DIM = Color(0xFF55555D)
    val LIGHT_TEXT_FAINT = Color(0xFF686870)
    const val LIGHT_HAIRLINE_ALPHA = 0.08f
    val LIGHT_HAIRLINE = Color.Black.copy(alpha = LIGHT_HAIRLINE_ALPHA)
    val LIGHT_GLASS_WHITE = Color.White
    const val LIGHT_GLASS_ALPHA = 0.30f
    val LIGHT_GLASS_TINT = LIGHT_GLASS_WHITE.copy(alpha = LIGHT_GLASS_ALPHA)
    /** 1.0.110 — 라이트 떠 있는 유리 틴트 알파 (0.08~0.16): 다크와 같이 맑고 투명한 유리로 통일 */
    const val LIGHT_GLASS_FLOATING_ALPHA = 0.12f
    const val LIGHT_GLASS_BUBBLE_ALPHA = 0.30f

    /** 1.0.106 — 물 표면 장력 림(meniscus): 상단 White 0.48 → 중간 0.10 → 하단 0.28 */
    const val SPECULAR_TOP_ALPHA = 0.26f
    const val SPECULAR_MID_ALPHA = 0.10f
    /** 하단 물 표면 장력 림 */
    const val BOTTOM_RIM_ALPHA = 0.16f
    /** 1.0.106 — 안쪽 아주 얇은 유리 광택 하이라이트 */
    const val INNER_GLOSS_ALPHA = 0.08f
    /** 1.0.106 — 컴포저 Conic 빔 굵기 (2.2dp 화이트-실버 광택 빔) */
    val BEAM_STROKE = 2.2.dp
    /** 빔 바깥 글로우 알파 */
    const val BEAM_GLOW_ALPHA = 0.35f
    /** 컴포저 모서리 (풀 필) */
    val COMPOSER_RADIUS = 28.dp
    /** 1.0.106 — 말풍선 진입 상승 거리 22dp · 시작 스케일 0.94 + LowBouncy 스프링 */
    val ENTER_LIFT = 22.dp
    const val ENTER_LIFT_DP = 22f
    const val ENTER_SCALE_FROM = 0.94f
    /** 1.0.106 — 물방울 스쿼시(누름) 비대칭 스케일: 가로로 퍼지고 세로로 눌린다 */
    const val PRESS_SCALE_X = 1.03f
    const val PRESS_SCALE_Y = 0.91f
    /** 레거시 호환 토큰 */
    const val PRESS_SCALE = 0.97f
    /** busy 밝기 전환 시간(ms) */
    const val BUSY_ANIM_MS = 900
    /** 앰비언트 오브 1회 드리프트 주기(ms) — 휴식 */
    const val AMBIENT_DRIFT_MS = 26_000
    /** busy(생각·작업 중)일 때 드리프트 주기(ms) — 살짝 빨라진다 */
    const val AMBIENT_DRIFT_FAST_MS = 13_000
    /** 앰비언트 수면 광원 개수 (white/silver caustic mist 3개) */
    const val AMBIENT_ORB_COUNT = 3
    /** 1.0.106 — 사용자 말풍선 그라데이션 끝 색 (무채색 실버) */
    val USER_BUBBLE_END = Color(0xFFB8B8BE)
    /** 1.0.111 — 사용자 말풍선 부드러운 차콜 그라데이션 (다크 #2C2C32 → #24242A) · 과한 흰 테두리 제거 */
    val USER_BUBBLE_DARK_START = Color(0xFF2C2C32)
    val USER_BUBBLE_DARK_END = Color(0xFF24242A)
    val USER_BUBBLE_LIGHT_START = Color(0xFF3A3A3C)
    val USER_BUBBLE_LIGHT_END = Color(0xFF2C2C2E)
    /** 사용자 말풍선 라운드 (우하단 꼬리 코너) */
    val USER_BUBBLE_RADIUS = 22.dp
    val USER_BUBBLE_TAIL = 6.dp
    /** Liquid Resonance Orb 기본 크기 */
    val ORB_SIZE = 152.dp
    /** 레거시 호환(1.0.104 리본 4색 → 1.0.106 물방울에서는 미사용) */
    const val ORB_RIBBON_COUNT = 4
    /** 1.0.106 — 물방울 오브 동심원 수면 파동 링 개수 */
    const val ORB_RIPPLE_RINGS = 2
    /** 1.0.106 — 물방울 오브 호흡 스케일 (1.0 ↔ 1.05) */
    const val ORB_PULSE_AMOUNT = 0.05f
    /** 실시간 백드롭 블러 반경 (1.0.108부터 AGSL 굴절 모드에는 쓰지 않고 API 31~32 폴백에만 쓰는 값) */
    val GLASS_BLUR_RADIUS = 28.dp
    /** 1.0.110 — 맑고 선명한 1.5dp 렌즈 블러: 뒤 글자·선·배경이 뭉개지지 않고 두꺼운 유리 베벨을 통과하며 선명하게 휘어 보인다 */
    /**
     * 1.0.116 — 사용자 지시: "투명한건데 뒤에는 뽀옅게 보여야함" — 유리 표면 틴트는 맑게 유지하고
     *   뒤로 비치는 배경을 12dp 프로스트 블러(10~14dp 범위)로 뽀옅고 부드럽게 뭉개 보이게 한다.
     *   (굴절 0.75f · 색분산 0.85px 는 그대로 절제된 톤 유지 — 블러 → 굴절 체인 순서 유지)
     */
    val REFRACTION_BLUR_RADIUS = 12.dp
    const val REFRACTION_BLUR_DP = 12f
    /** 1.0.106 — AGSL 광학 액체 굴절: 테두리 렌즈 밴드 기준 두께 (24dp · 큰 버튼의 상한) */
    val REFRACTION_BAND = 24.dp
    /** 1.0.110 — Apple iOS 26 두꺼운 베벨 밴드: 최소 16dp · 버튼 최소 변의 22% 비율 · 최대 버튼 반높이의 42% */
    val REFRACTION_BAND_MIN = 16.dp
    const val REFRACTION_BAND_RATIO = 0.22f
    const val REFRACTION_BAND_MAX_RATIO = 0.42f
    /**
     * 1.0.112 — 사용자 최종 톤: "인 듯 만 듯 그 정도만, 깔끔하게, 너무 과장스럽다".
     *  Snell 굴절 강도를 2.0 → 0.75 로 낮춰 바깥 베벨에서만 은은하게 휘는 듯 마는 듯하게 보인다.
     */
    const val REFRACTION_STRENGTH = 0.75f
    /**
     * 1.0.112 — 진짜 물리적 색분산(R/G/B 채널 픽셀 오프셋) 강도(px) · 0.85px 로 아주 살짝만.
     *  외곽 베벨(edgeCurve > 0.12)에서만 R/G/B 를 서로 다른 위치에서 샘플링한다 (중앙은 0).
     *  인위적인 무지개 색칠이 아니라서 배경이 무채색이면 맑은 투명 유리로만 보이고,
     *  밝은 글자·컬러가 굴절 베벨을 지나갈 때만 자연스러운 색수차 번짐이 생긴다.
     */
    const val CHROMATIC_STRENGTH_PX = 0.85f
    /** 1.0.110 — 중앙 맑은 렌즈의 미세 확대율 (0.96~0.98) */
    const val CENTER_ZOOM_MIN = 0.96f
    const val CENTER_ZOOM_MAX = 0.98f
    /** 스펙큘러 프레넬 림 강도 */
    const val SPECULAR_RIM_STRENGTH = 0.28f
    /** 1.0.110 — 대각선 이원 프레넬 림: 좌상단 주 광택 · 우하단 반사 바운스 · 1.2dp 스트로크 */
    /** 1.0.111 — 눈부신 순백 번쩍임 대신 차분한 실버 광택(0.58 · 0.36) */
    const val SPECULAR_DIAGONAL_TOP_ALPHA = 0.30f
    const val SPECULAR_DIAGONAL_BOTTOM_ALPHA = 0.18f
    val DIAGONAL_RIM_STROKE = 1.2.dp
    /** 1.0.110 — 라이트 모드 유리 경계 가시성: 밝은 흰색 외곽 스펙큘러(0.85~0.95) + 어두운 안쪽 컨택트 음영(0.10~0.16) */
    /** 1.0.111 — 라이트 모드 차분한 림: 컨택트 음영 0.12 + 외곽 스펙큘러 0.78 */
    const val LIGHT_RIM_SPECULAR_ALPHA = 0.46f
    const val LIGHT_RIM_INNER_SHADOW_ALPHA = 0.10f
    /** 1.0.111 레거시 호환 토큰 — 1.0.112 부터 인위적 무지개 가산 색칠을 제거해 셰이더에서 쓰지 않는다 (실제 색분산은 CHROMATIC_STRENGTH_PX) */
    const val PRISM_INTENSITY = 1.0f
    /**
     * 1.0.116 — 단일 유리 표면([noxGlassSurface]) 화이트 모드 수리 토큰.
     *  - 라이트 컨택트: 두꺼운 검은 테두리(2.4px · alpha 0.14) → 0.85dp 얇은 헤어라인(alpha 0.10 → 0.085 → 0.08)
     *  - 라이트 그림자: 어두운 찌꺼기 그림자(0.10 · 0.14) 제거 → 아주 옅은 회색 그림자(0.04 · 0.06)
     *  - 라이트 inner highlight: 뽀얀 흰 막 제거(0.18 → 0.10)
     */
    const val UNIFIED_CONTACT_STROKE_MULT = 0.85f
    const val LIGHT_CONTACT_ALPHA_TOP = 0.10f
    const val LIGHT_CONTACT_ALPHA_MID = 0.085f
    const val LIGHT_CONTACT_ALPHA_BOTTOM = 0.08f
    const val LIGHT_SHADOW_AMBIENT_ALPHA = 0.04f
    const val LIGHT_SHADOW_SPOT_ALPHA = 0.06f
    const val DARK_SHADOW_AMBIENT_ALPHA = 0.16f
    const val DARK_SHADOW_SPOT_ALPHA = 0.36f
    const val LIGHT_INNER_HIGHLIGHT_ALPHA = 0.10f
    /** 1.0.116 — 모든 박스·카드·버튼 공통 유리 모서리 기본값 */
    val UNIFIED_GLASS_RADIUS = 22.dp
    /** 1.0.110 — 유리 위 글자 가독성 보호: 중심부에만 얇게 까는 투명 스크림 (다크 Black 0.24 · 라이트 White 0.40) */
    const val GLASS_TEXT_SCRIM_DARK_ALPHA = 0.24f
    const val GLASS_TEXT_SCRIM_LIGHT_ALPHA = 0.40f
    /** 1.0.110 — 유리 위 플레이스홀더·보조 안내 대비 상향 (다크 0.68 · 라이트 0.62) */
    const val PLACEHOLDER_ALPHA_DARK = 0.68f
    const val PLACEHOLDER_ALPHA_LIGHT = 0.62f
    /** 1.0.110 — 유리 위 보조 아이콘 최소 대비 */
    const val GLASS_ICON_ALPHA_DARK = 0.82f
    /**
     * 터치 물결 리플 1회 지속 시간(ms) — 1.0.119 [B-4] 사용자: "물결 너무 빠르고 부자연스러워"
     * 520ms → 1050ms 여유로운 진행 + ease-out 감쇠 곡선 [RIPPLE_EASE_CURVE]
     */
    const val RIPPLE_MS = 1050
    /** 1.0.119 — 자연스러운 감쇠 곡선 (CubicBezier 0.16, 0.84, 0.28, 1.0) */
    val RIPPLE_EASE: CubicBezierEasing = CubicBezierEasing(0.16f, 0.84f, 0.28f, 1f)
    /** 1.0.119 — 잔물결 파동 폭·알파 페이드 완만도 */
    const val RIPPLE_WAVE_WIDTH_PX = 88f
    const val RIPPLE_FADE_POWER = 2.2f
    /** 1.0.106 — 터치 물결의 맑은 흰색 스펙큘러 코스틱 링 강도 */
    const val CAUSTIC_RING_STRENGTH = 0.42f
    /** 1.0.106 — 스크롤 속도 반응 유리 바: 최대 반응 속도(px/ms) · 최대 이동(±3dp) · 최소 스케일
     *  1.0.110 — 스크롤 시 버튼·입력창이 움직이거나 줄어드는 효과는 제거됨(토큰·순수 함수는 하위호환용으로 유지) */
    const val SCROLL_BOOST_MAX_VELOCITY = 4f
    const val SCROLL_BAR_MAX_SHIFT_DP = 3f
    const val SCROLL_BAR_MIN_SCALE = 0.985f
    /** 1.0.106 — 홈 순차 물결 진입 타이밍 */
    const val HOME_ORB_DROP_DP = 16f
    const val HOME_TITLE_LIFT_DP = 20f
    const val HOME_TITLE_DELAY_MS = 70L
    const val HOME_CAPSULE_LIFT_DP = 18f
    const val HOME_CAPSULE_STAGGER_MS = 60L
    const val HOME_CAPSULE_BASE_DELAY_MS = 140L
    /** 1.0.106 — 사이드바 깊이감 모션: 메인 화면 축소 0.94 · 블러 8dp */
    const val SIDEBAR_DEPTH_SCALE = 0.94f
    const val SIDEBAR_DEPTH_BLUR_DP = 8f
    /** 1.0.111 — 피클식 상·하단 Scroll Edge Blur Fade: 부드러운 다단 수직 그라데이션 페이드 */
    val SCROLL_EDGE_FADE_TOP = 116.dp
    /** InputBar보다 넉넉히 위(약 88dp)에서부터 화면 하단까지 페이드 */
    val SCROLL_EDGE_FADE_BOTTOM = 172.dp
    const val SCROLL_EDGE_BOTTOM_LIFT_DP = 88f
    const val SCROLL_EDGE_TOP_ALPHA_DARK = 0.85f
    const val SCROLL_EDGE_TOP_ALPHA_LIGHT = 0.88f
    const val SCROLL_EDGE_TOP_MID_ALPHA = 0.45f
    const val SCROLL_EDGE_BOTTOM_ALPHA = 0.78f
    /**
     * 1.0.112 — 사용자 지시: 상·하단은 검은색으로 가리는 벽이 아니라 **진짜 뿌옇게 흐려지는 블러**여야 한다.
     *  - 실제 backdrop GraphicsLayer 에 [SCROLL_EDGE_BLUR_RADIUS] BlurEffect 를 먹이고 수직 알파 마스크(DstIn)로 끝단을 1.0 → 0.0 으로 풀어 준다.
     *  - 가독성 보조로는 아주 얇은 배경색 틴트 [SCROLL_EDGE_TINT_ALPHA] 만 깐다 (절대 0.78~0.88 검은 벽 금지).
     */
    val SCROLL_EDGE_BLUR_RADIUS = 20.dp
    const val SCROLL_EDGE_BLUR_RADIUS_DP = 20f
    const val SCROLL_EDGE_TINT_ALPHA = 0.20f
    /**
     * 1.0.126 — 상·하단 ScrollEdgeFade 가 스크롤 중 매 프레임 전체 화면 백드롭을 다시 기록·블러하지 않도록
     * 레이어 재기록을 이 간격(ms) 이상으로 스로틀한다 (약 11fps · 최신 프레임은 그대로 보이며 비용만 1/3 이하).
     */
    const val SCROLL_EDGE_BLUR_RECORD_MS = 90L
}

/**
 * 1.0.126 — 스크롤 리스트(LazyColumn · verticalScroll) 안의 정적 유리 카드·행 전용 경량 모드 플래그.
 *
 *  true 면 [noxGlassSurface] 가 **매 프레임 backdrop 캡처 + 12dp 블러 + AGSL 굴절**을 건너뛰고
 *  시각적 유리 룩(이중 프레넬 굴절 림 · 스펙큘러 · 대각선 림 · 무채색 저불투명 틴트)은 그대로 그린다.
 *  상단 헤더·하단 InputBar 처럼 실제 배경이 바뀌는 곳은 이 플래그 밖에서 풀 유리(블러+굴절)를 유지한다.
 */
val LocalScrollLiteGlass: androidx.compose.runtime.ProvidableCompositionLocal<Boolean> =
    compositionLocalOf { false }

/** Liquid Glass 팔레트 — 다크/라이트 한 벌씩 */
data class LiquidGlassPalette(
    val dark: Boolean,
    val canvas: Color,
    val elevated: Color,
    val glassTint: Color,
    val glassFloating: Color,
    val glassSheet: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textDim: Color,
    val hairline: Color,
    val appleBlue: Color,
    val softLilac: Color,
    val ambientViolet: Color,
    val cyan: Color,
    val rose: Color,
    val highlight: Color,
    val rim: Color,
)

val LiquidGlassDark = LiquidGlassPalette(
    dark = true,
    canvas = LiquidGlassTokens.DARK_CANVAS,
    elevated = LiquidGlassTokens.DARK_ELEVATED,
    glassTint = LiquidGlassTokens.DARK_GLASS_TINT,
    glassFloating = LiquidGlassTokens.DARK_GLASS_BASE.copy(alpha = LiquidGlassTokens.DARK_GLASS_FLOATING_ALPHA),
    glassSheet = LiquidGlassTokens.DARK_ELEVATED.copy(alpha = 0.92f),
    textPrimary = LiquidGlassTokens.TEXT_PRIMARY,
    textSecondary = LiquidGlassTokens.TEXT_PRIMARY.copy(alpha = LiquidGlassTokens.TEXT_SECONDARY_ALPHA),
    textDim = LiquidGlassTokens.TEXT_PRIMARY.copy(alpha = LiquidGlassTokens.TEXT_DIM_ALPHA),
    hairline = LiquidGlassTokens.HAIRLINE,
    appleBlue = LiquidGlassTokens.APPLE_BLUE,
    softLilac = LiquidGlassTokens.SOFT_LILAC,
    ambientViolet = LiquidGlassTokens.AMBIENT_VIOLET,
    cyan = LiquidGlassTokens.CYAN,
    rose = LiquidGlassTokens.ROSE,
    highlight = Color.White,
    rim = Color.Black,
)

val LiquidGlassLight = LiquidGlassPalette(
    dark = false,
    canvas = LiquidGlassTokens.LIGHT_CANVAS,
    elevated = Color.White,
    glassTint = LiquidGlassTokens.LIGHT_GLASS_TINT,
    glassFloating = LiquidGlassTokens.LIGHT_GLASS_WHITE.copy(alpha = LiquidGlassTokens.LIGHT_GLASS_FLOATING_ALPHA),
    glassSheet = Color.White.copy(alpha = 0.96f),
    textPrimary = LiquidGlassTokens.LIGHT_TEXT,
    textSecondary = LiquidGlassTokens.LIGHT_TEXT.copy(alpha = LiquidGlassTokens.TEXT_SECONDARY_ALPHA),
    textDim = LiquidGlassTokens.LIGHT_TEXT.copy(alpha = LiquidGlassTokens.TEXT_DIM_ALPHA),
    hairline = LiquidGlassTokens.LIGHT_HAIRLINE,
    appleBlue = LiquidGlassTokens.APPLE_BLUE,
    softLilac = LiquidGlassTokens.SOFT_LILAC,
    ambientViolet = LiquidGlassTokens.AMBIENT_VIOLET,
    cyan = LiquidGlassTokens.CYAN,
    rose = LiquidGlassTokens.ROSE,
    highlight = Color.White,
    rim = Color.Black,
)

fun liquidGlassPalette(dark: Boolean): LiquidGlassPalette = if (dark) LiquidGlassDark else LiquidGlassLight

/** 글래스 변형 — 표면(카드) · 떠 있는 컨테이너(상단바·컴포저·원형 버튼) · 시트(바텀시트) */
enum class LiquidGlassVariant { SURFACE, FLOATING, SHEET, BUBBLE }

/** 변형별 반투명 서피스 색. tint 가 있으면 86% 섞어 포인트 버튼·활성 칩에 쓴다. */
fun glassSurfaceColor(
    palette: LiquidGlassPalette,
    variant: LiquidGlassVariant,
    tint: Color = Color.Transparent,
): Color {
    val base = when (variant) {
        LiquidGlassVariant.SURFACE -> palette.glassTint
        LiquidGlassVariant.FLOATING -> palette.glassFloating
        LiquidGlassVariant.SHEET -> palette.glassSheet
        LiquidGlassVariant.BUBBLE -> if (palette.dark) {
            LiquidGlassTokens.DARK_GLASS_BASE.copy(alpha = LiquidGlassTokens.DARK_GLASS_BUBBLE_ALPHA)
        } else {
            LiquidGlassTokens.LIGHT_GLASS_WHITE.copy(alpha = LiquidGlassTokens.LIGHT_GLASS_BUBBLE_ALPHA)
        }
    }
    return if (tint.alpha > 0.05f) lerp(base, tint, 0.86f) else base
}

/** 1.0.106 — 컴포저 빔 색 순서: 맑은 화이트-실버 광택(White 0.85 → White 0.25 → Transparent) — 무지개 회전 제거 */
fun composerBeamColors(palette: LiquidGlassPalette): List<Color> = listOf(
    Color.White.copy(alpha = 0.85f),
    Color.White.copy(alpha = 0.25f),
    Color.Transparent,
    Color.White.copy(alpha = 0.85f),
    Color.White.copy(alpha = 0.25f),
    Color.Transparent,
)

/** 시스템 애니메이터 배율(0 = 애니메이션 꺼짐/Reduce Motion) 판정 (순수 Kotlin) */
fun isReduceMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0.01f

/** busy 밝기 — Reduce Motion 이면 애니메이션 없이 고정 밝기 (순수 Kotlin)
 *  1.0.104 — 휴식(0.58)에도 오로라가 분명히 보이고, busy 면 1.0 까지 밝아진다. */
fun ambientBrightness(reduceMotion: Boolean, busyGlow: Float): Float =
    if (reduceMotion) 0.74f else 0.58f + 0.42f * busyGlow.coerceIn(0f, 1f)

/** 드리프트 위상 — Reduce Motion 이면 0(정적) (순수 Kotlin) */
fun ambientDriftPhase(reduceMotion: Boolean, phase: Float): Float = if (reduceMotion) 0f else phase

/**
 * 1.0.125 — 유휴(휴식) 배경 드리프트 절전: 한 바퀴(약 9초)를 [AMBIENT_IDLE_STEPS] 칸으로 양자화해
 *   같은 칸이면 상태가 변하지 않아 재그리기·백드롭 블러 재평가를 유발하지 않는다 (9초 / 24 ≈ 375ms 마다 1회 ≈ 2.7fps).
 */
const val AMBIENT_IDLE_STEPS = 24

/** 1.0.125 — 유휴 프레임 절전: [phase] 를 [steps] 칸으로 양자화한다 (순수 Kotlin · 단위 테스트 대상) */
fun quantizeAmbientPhase(phase: Float, steps: Int = AMBIENT_IDLE_STEPS): Float {
    val p = phase.coerceIn(0f, 1f)
    if (steps <= 1) return p
    val cell = kotlin.math.floor(p * steps).toInt().coerceIn(0, steps - 1)
    return cell.toFloat() / steps.toFloat()
}

/** 1.0.104 — Orb 리본 4색 순서: Cyan → Apple Blue → Soft Lilac → Soft Rose */
fun orbRibbonColors(palette: LiquidGlassPalette): List<Color> =
    listOf(palette.cyan, palette.appleBlue, palette.softLilac, palette.rose)

/** 1.0.104 — Orb 회전 위상 — Reduce Motion 이면 고정 구도(0.35) */
fun orbPhase(reduceMotion: Boolean, phase: Float): Float = if (reduceMotion) 0.35f else phase

/** 1.0.104 — Orb 호흡 스케일(1.0 ↔ 1.05) — Reduce Motion 이면 1.0 고정 */
fun orbPulseScale(reduceMotion: Boolean, breath: Float): Float =
    if (reduceMotion) 1f else 1f + 0.05f * breath.coerceIn(0f, 1f)

/**
 * 1.0.106 — 사용자 말풍선 그라데이션(무채색).
 * 1.0.111 — 눈부신 흰 0.14→0.08 대신 부드러운 차콜 그라데이션(다크 #2C2C32 → #24242A · 라이트 #3A3A3C → #2C2C2E).
 */
fun userBubbleGradientColors(palette: LiquidGlassPalette): List<Color> =
    if (palette.dark) {
        listOf(LiquidGlassTokens.USER_BUBBLE_DARK_START, LiquidGlassTokens.USER_BUBBLE_DARK_END)
    } else {
        listOf(LiquidGlassTokens.USER_BUBBLE_LIGHT_START, LiquidGlassTokens.USER_BUBBLE_LIGHT_END)
    }

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.111 — 피클식 상·하단 스크롤 엣지 페이드 (Scroll Edge Fade)
//   상단: 배경색 0.85/0.88 → 0.45 → 0.0 (채팅 글이 상단 버튼 아래로 깔끔히 사라진다)
//   하단: 0.0 → 0.35 → 0.78 다단 수직 페이드 (InputBar 모서리 바깥 검은 네모 없이 부드럽게 녹아든다)
//   터치를 소비하지 않는 장식 레이어 — 스크롤·버튼 클릭이 그대로 통과한다.
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.111 — 상단 스크롤 엣지 페이드 스톱 (position 0..1 → alpha). 0% 끝단은 완전 투명 */
fun scrollEdgeTopStops(dark: Boolean): List<Pair<Float, Float>> {
    val top = if (dark) LiquidGlassTokens.SCROLL_EDGE_TOP_ALPHA_DARK else LiquidGlassTokens.SCROLL_EDGE_TOP_ALPHA_LIGHT
    return listOf(0f to top, 0.45f to LiquidGlassTokens.SCROLL_EDGE_TOP_MID_ALPHA, 1f to 0f)
}

/** 1.0.111 — 하단 스크롤 엣지 페이드 스톱: alpha 0.0 → 0.35 → 0.78 다단 수직 페이드 (사각 경계 0px) */
fun scrollEdgeBottomStops(): List<Pair<Float, Float>> = listOf(
    0f to 0f,
    0.30f to 0.14f,
    0.58f to 0.35f,
    0.82f to 0.58f,
    1f to LiquidGlassTokens.SCROLL_EDGE_BOTTOM_ALPHA,
)

enum class ScrollEdge { TOP, BOTTOM }

/**
 * 1.0.112 — 상·하단 블러 페이드의 **수직 알파 마스크** 스톱 (position 0..1 → mask alpha).
 *  - TOP: 위 끝단 alpha 1.0(가장 진하게 뿌옇게) → 0.45 → 0.0(아래로 갈수록 원래 선명한 화면)
 *  - BOTTOM: 위 0.0 → ... → 아래 끝단 alpha 1.0
 *  모드(다크/라이트)와 무관하게 같은 마스크를 쓴다 — 색을 칠하는 게 아니라 블러를 드러내고 감추는 마스크다.
 */
fun scrollEdgeMaskStops(edge: ScrollEdge): List<Pair<Float, Float>> = when (edge) {
    ScrollEdge.TOP -> listOf(0f to 1f, 0.30f to 0.78f, 0.58f to 0.42f, 0.82f to 0.16f, 1f to 0f)
    ScrollEdge.BOTTOM -> listOf(0f to 0f, 0.30f to 0.16f, 0.58f to 0.42f, 0.82f to 0.78f, 1f to 1f)
}

/**
 * 1.0.111 — Scroll Edge Fade.
 * 1.0.112 — 피클식 **진짜 블러 페이드**: 검은/배경색 단색으로 덮어 가리는 그라데이션이 아니라,
 *   실제 backdrop [GraphicsLayer] 를 BlurEffect([LiquidGlassTokens.SCROLL_EDGE_BLUR_RADIUS])로 뿌옇게 흐린 뒤
 *   `CompositingStrategy.Offscreen` + `BlendMode.DstIn` 수직 알파 마스크로 끝단을 1.0 → 0.0 으로 서서히 풀어 준다.
 *   가독성 보조로 아주 얇은 배경색 틴트(0.20)만 보조로 깔린다 — 0.78~0.88 검은 벽을 치지 않는다.
 *   API 30 이하(BlurEffect 미지원)에서만 기존 반투명 그라데이션 폴백을 그린다.
 *   pointerInput/clickable 을 붙이지 않아 터치가 그대로 아래 스크롤 영역으로 통과한다.
 */
@Composable
fun ScrollEdgeFade(edge: ScrollEdge, modifier: Modifier = Modifier) {
    val bg = NexusColors.Bg
    val stops = when (edge) {
        ScrollEdge.TOP -> scrollEdgeTopStops(NexusColors.isDark)
        ScrollEdge.BOTTOM -> scrollEdgeBottomStops()
    }
    // 1.0.112 — API 31+ 에서는 실제 백드롭 블러 + 수직 알파 마스크로 "뿌옇게" 페이드한다
    val backdrop = LocalBackdropBlurState.current
    val blurEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && backdrop != null
    if (!blurEnabled) {
        // API 30 이하(블러 미지원) 폴백 — 기존 반투명 그라데이션
        Box(
            modifier.drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = stops.map { (pos, alpha) -> pos to bg.copy(alpha = alpha) }.toTypedArray(),
                        startY = 0f,
                        endY = size.height,
                    ),
                )
            }
        )
        return
    }
    val density = LocalDensity.current
    val blurPx = with(density) { LiquidGlassTokens.SCROLL_EDGE_BLUR_RADIUS.toPx() }
    val tintStops = when (edge) {
        ScrollEdge.TOP -> arrayOf(0f to LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA, 0.55f to LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA * 0.4f, 1f to 0f)
        ScrollEdge.BOTTOM -> arrayOf(0f to 0f, 0.45f to LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA * 0.4f, 1f to LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA)
    }
    val maskStops = scrollEdgeMaskStops(edge)
    val blurLayer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    // 1.0.126 — 그라데이션 색 정지 배열을 remember 로 캐시 (스크롤 프레임마다 배열·문자열 할당 제거)
    val tintStopsCached = remember(edge, bg) { tintStops.map { (pos, alpha) -> pos to bg.copy(alpha = alpha) }.toTypedArray() }
    val maskStopsCached = remember(edge) { maskStops.map { (pos, alpha) -> pos to Color.Black.copy(alpha = alpha) }.toTypedArray() }
    // 1.0.126 — 백드롭 재기록 스로틀 시각 (drawBehind 안에서 갱신 · 매 스크롤 픽셀마다 전체 화면 재블러 금지)
    val lastRecordAt = remember { longArrayOf(0L) }
    Box(
        modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            // DstIn 알파 마스크가 이 레이어 안에서만 먹도록 오프스크린 합성
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawBehind {
                // ① 배경 소스 레이어를 같은 화면 위치에 기록하고 BlurEffect 로 뿌옇게 흐린다
                //    1.0.126 — [SCROLL_EDGE_BLUR_RECORD_MS] 간격으로만 재기록해 스크롤 중 비용을 대폭 줄인다
                val now = android.os.SystemClock.uptimeMillis()
                if (lastRecordAt[0] == 0L || now - lastRecordAt[0] >= LiquidGlassTokens.SCROLL_EDGE_BLUR_RECORD_MS) {
                    lastRecordAt[0] = now
                    val dx = backdrop.origin.x - origin.x
                    val dy = backdrop.origin.y - origin.y
                    blurLayer.record {
                        translate(left = dx, top = dy) { drawLayer(backdrop.layer) }
                    }
                    blurLayer.renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                }
                drawLayer(blurLayer)
                // ② 아주 얇은 배경색 틴트(가독성 보조 · 0.20)만 살짝 더한다 — 검은 벽 아님
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = tintStopsCached,
                        startY = 0f,
                        endY = size.height,
                    ),
                )
                // ③ DstIn 수직 알파 마스크 — 끝단 alpha 1.0(블러 유지) → 0.0(원래 선명한 화면) 으로 서서히 풀어 준다
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = maskStopsCached,
                        startY = 0f,
                        endY = size.height,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.106 — 체감형 액체·물방울 모션 순수 함수 (단위 테스트 대상)
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.106 — 물방울 오브 외곽선 반지름 배율: 여러 하모닉 sin 합으로 외곽선 자체가 천천히 출렁인다. Reduce Motion 이면 1.0 고정 */
fun waterDropRadiusScale(angle: Float, phase: Float, amplitude: Float = 1f, reduceMotion: Boolean = false): Float {
    if (reduceMotion) return 1f
    val p = phase * 2f * PI.toFloat()
    return 1f + amplitude * (
        0.040f * sin(angle * 3f + p) +
        0.026f * sin(angle * 5f - p * 1.3f + 1.2f) +
        0.015f * cos(angle * 2f + p * 0.7f + 0.4f)
    )
}

/** 1.0.106 — 물방울 터치 스퀴시: squeeze(1=눌림 → 0=스프링 복원) 에 따른 비대칭 스케일 (가로 확장 · 세로 눌림) */
fun orbSquashScaleX(squeeze: Float): Float = 1f + 0.08f * squeeze.coerceIn(-0.6f, 1.2f)
fun orbSquashScaleY(squeeze: Float): Float = 1f - 0.12f * squeeze.coerceIn(-0.6f, 1.2f)

/** 1.0.106 — 동심원 수면 파동 반지름 배율 (progress 0→1 : 물방울 반지름 0.74r → 1.14r 로 퍼진다) */
fun orbRippleRingScale(progress: Float): Float = 0.74f + 0.40f * progress.coerceIn(0f, 1f)

/** 1.0.106 — 동심원 수면 파동 투명도 (progress 0→1 : (1-p)^2 로 부드럽게 사라짐) */
fun orbRippleRingAlpha(progress: Float): Float {
    val f = (1f - progress.coerceIn(0f, 1f))
    return f * f * 0.32f
}

/** 1.0.106 — 스크롤 속도(px/ms) → 0..1 반응 강도 */
fun scrollReactiveBoost(velocityPxPerMs: Float): Float =
    (kotlin.math.abs(velocityPxPerMs) / LiquidGlassTokens.SCROLL_BOOST_MAX_VELOCITY).coerceIn(0f, 1f)

/** 1.0.106 — 스크롤 반응 유리 바 압축 스케일 (1.0 → 0.985) */
fun scrollBarScale(boost: Float): Float =
    1f - (1f - LiquidGlassTokens.SCROLL_BAR_MIN_SCALE) * boost.coerceIn(0f, 1f)

/** 1.0.106 — 스크롤 반응 유리 바 수직 패럴랙스 이동(dp, ±3dp): 스크롤 방향에 따라 살짝 따라 흐른다 */
fun scrollBarParallaxDp(velocityPxPerMs: Float): Float {
    val boost = scrollReactiveBoost(velocityPxPerMs)
    val dir = if (velocityPxPerMs >= 0f) 1f else -1f
    return LiquidGlassTokens.SCROLL_BAR_MAX_SHIFT_DP * boost * dir
}

/** 1.0.106 — 사이드바 깊이감 모션: 메인 화면 스케일 (open 0→1 : 1.0 → 0.94) */
fun sidebarDepthScale(open: Float): Float =
    1f - (1f - LiquidGlassTokens.SIDEBAR_DEPTH_SCALE) * open.coerceIn(0f, 1f)

/** 1.0.106 — 사이드바 깊이감 모션: 메인 화면 블러(dp) (open 0→1 : 0 → 8dp) */
fun sidebarDepthBlurDp(open: Float): Float =
    LiquidGlassTokens.SIDEBAR_DEPTH_BLUR_DP * open.coerceIn(0f, 1f)

@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        isReduceMotion(scale)
    }
}

/**
 * 1.0.104 — 배경 뒤에 대형 방사형 오로라 오브 **3개**가 드리프트한다.
 *   1) 좌상단  Ambient Violet → Apple Blue
 *   2) 우하단  Apple Blue → Cyan
 *   3) 우상단  Soft Rose → Ambient Violet
 * 1.0.103 에서는 알파가 너무 약해 검은 화면처럼 보였다 — 이제 휴식 중에도 채도·크기가 분명히 보이고,
 * [busy] (생각/작업 중)면 900ms 에 밝아지며 드리프트도 2배 빨라진다(26s → 13s). Reduce Motion 이면 정적.
 */
@Composable
fun AmbientBackdrop(busy: Boolean, modifier: Modifier = Modifier) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val glow by animateFloatAsState(
        targetValue = if (busy) 1f else 0f,
        animationSpec = tween(LiquidGlassTokens.BUSY_ANIM_MS, easing = NexusMotion.EaseOut),
        label = "ambientBusy",
    )
    val drift = rememberInfiniteTransition(label = "ambientDrift")
    val rawPhase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(
                durationMillis = if (busy) LiquidGlassTokens.AMBIENT_DRIFT_FAST_MS else LiquidGlassTokens.AMBIENT_DRIFT_MS,
                easing = LinearEasing,
            )
        ),
        label = "ambientPhase",
    )
    // 1.0.125 — GPU 렉 박멸: 휴식 중에는 드리프트 위상을 24칸으로 양자화한 값만 읽어 매 프레임 재그리기·백드롭 블러 재평가를 멈춘다
    //           (약 375ms 마다 1회 ≈ 2.7fps). 작업 중(busy)에만 60fps 로 부드럽게 흐른다.
    val idlePhase by remember { derivedStateOf { quantizeAmbientPhase(rawPhase, AMBIENT_IDLE_STEPS) } }
    val phase = if (busy) rawPhase else idlePhase
    val p = ambientDriftPhase(reduce, phase)
    val bright = ambientBrightness(reduce, glow)
    Canvas(modifier.fillMaxSize()) {
        drawRect(palette.canvas)
        val w = size.width
        val h = size.height
        val angle = p * 2f * PI.toFloat()
        val dark = palette.dark
        val span = maxOf(w, h)

        // 1) 좌상단 — Ambient Violet → Apple Blue
        //    1.0.113 — 설정·본문 영역이 밝은 회색으로 들떠 글씨가 묻히지 않도록 광원 알파를 대폭 낮췄다
        val c1 = Offset(w * (0.18f + 0.10f * sin(angle)), h * (0.16f + 0.07f * cos(angle)))
        val r1 = span * 0.70f
        val a1 = (if (dark) 0.22f else 0.12f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.ambientViolet.copy(alpha = a1),
                    0.45f to palette.appleBlue.copy(alpha = a1 * 0.62f),
                    1f to Color.Transparent,
                ),
                center = c1,
                radius = r1,
            ),
            radius = r1,
            center = c1,
        )

        // 2) 우하단 — Apple Blue → Cyan
        val c2 = Offset(w * (0.86f - 0.10f * sin(angle + 1.3f)), h * (0.82f - 0.06f * cos(angle + 0.7f)))
        val r2 = span * 0.64f
        // 1.0.113 — 우하단 밝은 회색 글로우 대폭 축소 (설정 화면 본문 영역 가독성 보호)
        val a2 = (if (dark) 0.16f else 0.08f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.appleBlue.copy(alpha = a2),
                    0.50f to palette.cyan.copy(alpha = a2 * 0.62f),
                    1f to Color.Transparent,
                ),
                center = c2,
                radius = r2,
            ),
            radius = r2,
            center = c2,
        )

        // 3) 우상단 — Soft Rose → Ambient Violet
        val c3 = Offset(w * (0.80f + 0.08f * sin(angle + 2.4f)), h * (0.30f + 0.08f * cos(angle + 1.9f)))
        val r3 = span * 0.52f
        val a3 = (if (dark) 0.12f else 0.06f) * bright
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to palette.rose.copy(alpha = a3),
                    0.48f to palette.ambientViolet.copy(alpha = a3 * 0.55f),
                    1f to Color.Transparent,
                ),
                center = c3,
                radius = r3,
            ),
            radius = r3,
            center = c3,
        )
    }
}

/**
 * 1.0.121 — GPU 렉 최적화: noxGlassSurface 의 drawWithContent 가 프레임마다 새로 만들던 림 Brush 7개를
 * 크기·팔레트·테두리 알파가 바뀔 때만 다시 만들고 재사용한다 (시각 효과·색·두께는 100% 동일).
 */
private class GlassRimBrushCache {
    private var w = -1f
    private var h = -1f
    private var dark = false
    private var highlight: Color = Color.Unspecified
    private var rimColor: Color = Color.Unspecified
    private var borderAlpha = -1f
    var scrim: Brush? = null
    var contact: Brush? = null
    var specular: Brush? = null
    var innerHighlight: Brush? = null
    var rim: Brush? = null
    var meniscus: Brush? = null
    var diagonalRim: Brush? = null

    /** 크기·팔레트·테두리 알파가 바뀌면 true — 그때만 Brush 들을 다시 만든다 */
    fun prepare(size: Size, palette: LiquidGlassPalette, alpha: Float): Boolean {
        if (size.width == w && size.height == h && dark == palette.dark &&
            highlight == palette.highlight && rimColor == palette.rim && borderAlpha == alpha) return false
        w = size.width
        h = size.height
        dark = palette.dark
        highlight = palette.highlight
        rimColor = palette.rim
        borderAlpha = alpha
        return true
    }
}

/**
 * 1.0.116 — 단일 진실 공급원(Single Source of Truth) 유리 표면 [noxGlassSurface].
 *   채팅바([InputBar])가 쓰던 파이프라인을 글자 하나 안 틀리게 그대로 옮겨 온 **앱의 유일한 유리 박스/카드/버튼 코드**다.
 *   앱 안의 모든 박스·카드·버튼(InputBar, GlassIconButton, GuestLoginChip, ModelChip, CircleButton, PillButton,
 *   ClaudeCard, SectionCard, GroupBox, SettingsHub 카드/아코디언, WritingBoxCard, RichBlockView, SourceCard,
 *   ThinkingCard, ArtifactCard, SidebarRow …)이 예외 없이 이 함수 하나만 호출한다.
 *
 *   실행 순서(채팅바와 동일):
 *     ① [liquidTouchRipple] — 터치 지점 물결 리플(이벤트를 소비하지 않아 클릭·입력이 그대로 동작)
 *     ② [glassBackdropBlur] — 실시간 백드롭 블러 + AGSL 액체 굴절(정확한 모서리 반경으로 굴절 밴드 정렬)
 *     ③ shadow(clip = true) — 모양 밖으로 찌꺼기가 새지 않는 절제된 그림자(라이트 모드에서는 거의 보이지 않게)
 *     ④ clip(shape) + 맑은 FLOATING 유리 틴트의 수직 휘도 그라데이션
 *     ⑤ 중앙 투명 가독성 보호 스크림 → 글자/아이콘 → 스펙큘러·대각선 프레넬·메니스커스 림(테두리는 shape 안에만)
 *
 *   글자·아이콘은 이 레이어 위에 선명하게 그려진다(글자 레이어에는 RenderEffect 금지).
 *   [variant] 구분(SURFACE/SHEET/FLOATING/BUBBLE)에 따른 별도 그라데이션·불투명 분기는 1.0.116 에서 없앴다.
 */
@Composable
fun Modifier.noxGlassSurface(
    shape: Shape = RoundedCornerShape(22.dp),
    /** 모서리 반경(dp). null 이면 [shape](RoundedCornerShape 등)에서 실제 반경을 읽어 셰이더와 정확히 맞춘다. */
    cornerRadius: Dp? = null,
    tint: Color = Color.Transparent,
    borderAlpha: Float = 1f,
    /** 터치 물결 리플(Reduce Motion 이면 자동 꺼짐). 끄려면 false. */
    enableRipple: Boolean = true,
    /** 화면 루트의 [LocalBackdropBlurState] 대신 명시적으로 넘길 백드롭 소스(InputBar 등) */
    backdropOverride: BackdropBlurState? = null,
    elevation: Dp = 8.dp,
    surfaceAlpha: Float = 1f,
    /** 1.0.126 — 스크롤 리스트 안 정적 아이템 경량 모드: backdrop 캡처·블러·AGSL 굴절을 건너뛰고 유리 룩(림·틴트)만 유지 */
    liteInScroll: Boolean = false,
): Modifier {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val backdrop = backdropOverride ?: LocalBackdropBlurState.current
    val reduceMotion = rememberReduceMotion()
    val ripple = rememberLiquidRippleState()
    LiquidRippleAnimator(ripple)
    // 1.0.116 — 모든 박스가 채팅바와 같은 맑은 FLOATING 유리 틴트를 쓴다 (SURFACE/SHEET 별도 분기 삭제)
    val baseSurface = glassSurfaceColor(palette, LiquidGlassVariant.FLOATING, tint)
    val surface = if (surfaceAlpha >= 1f) baseSurface else baseSurface.copy(alpha = baseSurface.alpha * surfaceAlpha)
    // 1.0.121 — GPU 렉 최적화: 림 Brush 7개 캐시 (프레임마다 Brush·colorStops 배열 할당 제거 · 효과 100% 동일)
    val rimBrushes = remember { GlassRimBrushCache() }
    fun rebuildRimBrushes(size: Size) {
        // ① 유리 위 글자 가독성 보호(Contrast Protection): 중앙부에만 얇은 투명 스크림
        //    (다크 Black 0.24 · 라이트 White 0.40 — 굴절은 그대로 비친다)
        val scrimColor = if (palette.dark) {
            Color.Black.copy(alpha = LiquidGlassTokens.GLASS_TEXT_SCRIM_DARK_ALPHA)
        } else {
            Color.White.copy(alpha = LiquidGlassTokens.GLASS_TEXT_SCRIM_LIGHT_ALPHA)
        }
        val reach = maxOf(size.width, size.height) * 0.62f
        val brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to scrimColor,
                0.62f to scrimColor.copy(alpha = scrimColor.alpha * 0.72f),
                1f to Color.Transparent,
            ),
            center = Offset(size.width / 2f, size.height / 2f),
            radius = reach,
        )
        rimBrushes.scrim = brush
        // ② 라이트 모드 컨택트 헤어라인 (0.10 → 0.085 → 0.08)
        rimBrushes.contact = if (!palette.dark) Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.Black.copy(alpha = LiquidGlassTokens.LIGHT_CONTACT_ALPHA_TOP * borderAlpha),
                0.5f to Color.Black.copy(alpha = LiquidGlassTokens.LIGHT_CONTACT_ALPHA_MID * borderAlpha),
                1f to Color.Black.copy(alpha = LiquidGlassTokens.LIGHT_CONTACT_ALPHA_BOTTOM * borderAlpha),
            ),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ) else null
        // ③ 상단 스펙큘러 하이라이트 (좌상단 → 상단)
        val specular = Brush.linearGradient(
            colorStops = arrayOf(
                0f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_TOP_ALPHA * borderAlpha),
                0.42f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_MID_ALPHA * borderAlpha),
                1f to Color.Transparent,
            ),
            start = Offset.Zero,
            end = Offset(size.width, size.height * 0.62f),
        )
        rimBrushes.specular = specular
        // ④ 절제된 inner lens highlight — 상단 가장자리에만 빛이 맺혀 유리 두께가 느껴진다 (라이트 0.10)
        val innerHighlight = Brush.linearGradient(
            colorStops = arrayOf(
                0f to palette.highlight.copy(alpha = if (palette.dark) 0.10f else LiquidGlassTokens.LIGHT_INNER_HIGHLIGHT_ALPHA),
                0.22f to palette.highlight.copy(alpha = 0.035f),
                0.62f to Color.Transparent,
                1f to Color.Transparent,
            ),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.9f, size.height * 0.72f),
        )
        rimBrushes.innerHighlight = innerHighlight
        // ⑤ 하단 미세 다크 림
        val rim = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.Transparent,
                1f to palette.rim.copy(alpha = LiquidGlassTokens.BOTTOM_RIM_ALPHA * borderAlpha),
            ),
            start = Offset(size.width * 0.25f, size.height * 0.5f),
            end = Offset(size.width * 0.5f, size.height),
        )
        rimBrushes.rim = rim
        // ⑥ 물 표면 장력 림(meniscus): 상단 → 중간 → 하단 (1dp)
        val meniscus = Brush.verticalGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = LiquidGlassTokens.SPECULAR_TOP_ALPHA * borderAlpha),
                0.5f to Color.White.copy(alpha = LiquidGlassTokens.SPECULAR_MID_ALPHA * borderAlpha),
                1f to Color.White.copy(alpha = LiquidGlassTokens.BOTTOM_RIM_ALPHA * borderAlpha),
            ),
            startY = 0f,
            endY = size.height,
        )
        rimBrushes.meniscus = meniscus
        // ⑦ Apple iOS 26 대각선 이원 프레넬 림: 좌상단 밝은 흰색 → 중간 투명 → 우하단 반사 바운스 (1.2dp)
        val diagTopAlpha = if (palette.dark) LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA else LiquidGlassTokens.LIGHT_RIM_SPECULAR_ALPHA
        val diagonalRim = Brush.linearGradient(
            colorStops = arrayOf(
                0f to palette.highlight.copy(alpha = diagTopAlpha * borderAlpha),
                0.20f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_MID_ALPHA * borderAlpha),
                0.50f to Color.Transparent,
                0.80f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_MID_ALPHA * borderAlpha),
                1f to palette.highlight.copy(alpha = LiquidGlassTokens.SPECULAR_DIAGONAL_BOTTOM_ALPHA * borderAlpha),
            ),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
        rimBrushes.diagonalRim = diagonalRim
    }
    // 1.0.126 — 스크롤 리스트 안(또는 liteInScroll=true)에서는 매 프레임 backdrop 캡처 + 12dp 블러 + AGSL 굴절을 건너뛴다
    val scrollLite = liteInScroll || LocalScrollLiteGlass.current
    val lens = if (backdrop != null && !scrollLite) {
        Modifier.liquidTouchRipple(ripple, enabled = enableRipple && !reduceMotion)
            .glassBackdropBlur(backdrop, shape, liquidRefraction = true, cornerRadius = cornerRadius, ripple = ripple)
    } else Modifier
    // 1.0.126 — 스크롤 아이템은 graphicsLayer(clip) 로 카드 단위 분리해 스크롤 시 재합성 범위를 격리한다
    val liteLayer = if (scrollLite) Modifier.graphicsLayer { clip = true } else Modifier
    return this
        .then(lens)
        .shadow(
            elevation = elevation,
            shape = shape,
            // 1.0.110 — 둥근 모서리 바깥으로 그림자·레이어 찌꺼기가 새지 않게 shadow 레이어도 shape 로 클립한다
            clip = true,
            // 1.0.116 — 라이트 모드: 어두운 찌꺼기 그림자를 없애고 아주 옅은 회색 그림자만 남긴다 (0.04 · 0.06)
            ambientColor = if (palette.dark) palette.appleBlue.copy(alpha = LiquidGlassTokens.DARK_SHADOW_AMBIENT_ALPHA)
                           else palette.rim.copy(alpha = LiquidGlassTokens.LIGHT_SHADOW_AMBIENT_ALPHA),
            spotColor = palette.rim.copy(
                alpha = if (palette.dark) LiquidGlassTokens.DARK_SHADOW_SPOT_ALPHA else LiquidGlassTokens.LIGHT_SHADOW_SPOT_ALPHA,
            ),
        )
        .clip(shape)
        // 1.0.104 — 단색 채우기 대신 수직 휘도 그라데이션: 밝은 유리(상단) → surface → 어두운 림(하단)
        // 1.0.116 — 라이트 모드에서 뽀얗게 뜨던 흰 하이라이트(0.24f) 제거 — 채팅바와 같은 절제된 0.06f 수직 그라데이션만 남긴다.
        .background(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to lerp(surface, palette.highlight, if (palette.dark) 0.03f else 0.06f),
                    0.38f to surface,
                    1f to lerp(surface, palette.rim, if (palette.dark) 0.05f else 0.02f),
                ),
                start = Offset.Zero,
                end = Offset(0f, 720f),
            ),
            shape = shape,
        )
        .then(liteLayer)
        .drawWithContent {
            // 1.0.121 — 0 크기(IntSize.Zero)·비가시 유리는 스크림·림 패스를 아예 타지 않는다
            if (size.width <= 0f || size.height <= 0f) return@drawWithContent
            // 1.0.121 — GPU 렉 최적화: 매 프레임 만들던 7개 림 Brush 를 캐시하고 바뀔 때만 재생성
            if (rimBrushes.prepare(size, palette, borderAlpha)) rebuildRimBrushes(size)
            // ① 유리 위 글자 가독성 보호(Contrast Protection): 채팅바와 동일하게 중앙부에만 얇은 투명 스크림을 깐다.
            //    굴절은 그대로 비치되 글자·아이콘이 밝은 배경에 묻히지 않는다 (다크 Black 0.24 · 라이트 White 0.40).
            drawRect(brush = rimBrushes.scrim!!)
            drawContent()
            val outline = shape.createOutline(size, layoutDirection, this)
            val stroke = 1.dp.toPx()
            // ② 1.0.116 — 라이트 모드 컨택트: 두껍고 지저분하던 2.4배 두께의 검은 테두리를
            //    0.85dp 얇은 헤어라인(alpha 0.10 → 0.085 → 0.08)으로 다듬어 흰 배경 위에서도 유리 경계만 또렷하게 남긴다.
            if (!palette.dark) {
                val contact = rimBrushes.contact!!
                drawOutline(outline, contact, style = Stroke(stroke * LiquidGlassTokens.UNIFIED_CONTACT_STROKE_MULT))
            }
            // ③ 상단 스펙큘러 하이라이트 (좌상단 → 상단)
            val specular = rimBrushes.specular!!
            drawOutline(outline, specular, style = Stroke(stroke))
            // ④ 절제된 inner lens highlight — 상단 가장자리에만 빛이 맺혀 유리 두께가 느껴진다 (라이트 0.10)
            val innerHighlight = rimBrushes.innerHighlight!!
            drawOutline(outline, innerHighlight, style = Stroke(stroke * 2.2f))
            // ⑤ 하단 미세 다크 림
            val rim = rimBrushes.rim!!
            drawOutline(outline, rim, style = Stroke(stroke))
            // ⑥ 물 표면 장력 림(meniscus): 상단 → 중간 → 하단 (1dp)
            val meniscus = rimBrushes.meniscus!!
            drawOutline(outline, meniscus, style = Stroke(stroke))
            // ⑦ Apple iOS 26 대각선 이원 프레넬 림: 좌상단 밝은 흰색 → 중간 투명 → 우하단 반사 바운스 (1.2dp)
            val diagonalRim = rimBrushes.diagonalRim!!
            drawOutline(outline, diagonalRim, style = Stroke(LiquidGlassTokens.DIAGONAL_RIM_STROKE.toPx()))
        }
}

/**
 * 1.0.103 — [liquidGlass] 하위 호환 래퍼.
 * 1.0.116 부터 실제 그리기는 전부 [noxGlassSurface] 단일 파이프라인이 담당한다.
 * [variant]·[surfaceAlpha] 는 1.0.103~1.0.115 호출부를 깨지 않기 위한 인자일 뿐, 별도 유리 분기를 만들지 않는다.
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(22.dp),
    variant: LiquidGlassVariant = LiquidGlassVariant.SURFACE,
    borderAlpha: Float = 1f,
    tint: Color = Color.Transparent,
    surfaceAlpha: Float = 1f,
): Modifier = this.noxGlassSurface(
    shape = shape,
    cornerRadius = null,
    tint = if (variant == LiquidGlassVariant.BUBBLE) Color.Transparent else tint,
    borderAlpha = borderAlpha,
    surfaceAlpha = surfaceAlpha,
)

/**
 * API 31+ 에서만 배경 전용(빈) 레이어에 RenderEffect 블러를 건다.
 * 글자가 들어가는 노드에 직접 걸면 글자까지 블러되므로 반드시 [GlassBackdropScrim] 처럼 빈 Box 에만 사용한다.
 */
fun Modifier.backdropBlur(radius: Dp = 22.dp, enabled: Boolean = true): Modifier =
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        this
    } else {
        this.graphicsLayer {
            val r = radius.toPx().coerceAtLeast(0.1f)
            renderEffect = BlurEffect(r, r, TileMode.Clamp)
        }
    }

/**
 * 플로팅 컨테이너/시트 뒤에 까는 **배경 전용** 유리 레이어(빈 Box).
 * API 31+ 는 RenderEffect 블러, 그 미만은 반투명 스크림 폴백. 글자 레이어는 이 위에 따로 그린다.
 */
@Composable
fun GlassBackdropScrim(
    shape: Shape = RoundedCornerShape(28.dp),
    modifier: Modifier = Modifier,
    blurRadius: Dp = 22.dp,
    dim: Float = 0.32f,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    Box(
        modifier
            .clip(shape)
            .backdropBlur(blurRadius)
            .background(Color.Black.copy(alpha = if (palette.dark) dim else dim * 0.22f))
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.104 — 진짜 실시간 백드롭 블러 (Haze 스타일 배경 분리 오버레이, 순수 Compose)
//
//  * [backdropSource] 를 붙인 배경(스크롤되는 채팅 목록)은 매 프레임 자기 내용을 [GraphicsLayer] 에 기록한다.
//  * 유리 바([glassBackdropBlur])는 그 레이어를 **자기 모양대로 잘라내고 BlurEffect(RenderEffect)로 흐려** 그 뒤에 깐다.
//    글자·아이콘은 그 위에 선명하게 따로 그려진다(글자 블러 없음).
//  * Android 12+ (API 31+) 에서만 블러 — 그 아래에서는 아무것도 그리지 않고 [liquidGlass] 스크림이 대신한다.
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.104 — 실시간 백드롭 블러 소스 상태(배경 GraphicsLayer + 루트 좌표) */
class BackdropBlurState internal constructor(
    internal val layer: GraphicsLayer,
) {
    internal var origin: Offset = Offset.Zero
}

/**
 * 1.0.108 — 화면 루트가 제공하는 백드롭 소스 상태.
 * 어떤 버튼 컴포저블이든 상태를 파라미터로 받지 않고도 이 로컬을 읽어
 * 자기 모양(원·캡슐)대로 뒤 배경을 실제 광학 굴절(AGSL)시키는 물방울 렌즈가 된다.
 * 기록 중인 장면(backdropSource) 내부에서는 반드시 null 로 덮어써 자기 자신을 굴절시키는 재귀를 막는다.
 */
val LocalBackdropBlurState = compositionLocalOf<BackdropBlurState?> { null }

@Composable
fun rememberBackdropBlurState(): BackdropBlurState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { BackdropBlurState(layer) }
}

/**
 * 1.0.104 — 이 노드의 내용을 매 프레임 [BackdropBlurState.layer] 에 기록하면서 화면에도 그대로 그린다.
 * 유리 바 뒤로 흘러가는 스크롤 컨텐츠(채팅 목록·빈 화면)에 붙인다.
 */
fun Modifier.backdropSource(state: BackdropBlurState): Modifier =
    this
        .onGloballyPositioned { state.origin = it.positionInRoot() }
        .drawWithContent {
            // 1.0.121 — GPU 렉 최적화: 0 크기(IntSize.Zero)·비가시 배경 소스는 레이어 기록을 건너뛴다
            if (size.width <= 0f || size.height <= 0f) return@drawWithContent
            state.layer.record { this@drawWithContent.drawContent() }
            drawLayer(state.layer)
        }

// ─────────────────────────────────────────────────────────────────────────────
// 1.0.105 — AGSL RuntimeShader 광학 액체 굴절 (Optical Liquid Glass Refraction, Android 13+ / API 33+)
//
//  * [LIQUID_GLASS_AGSL] — 순수 AGSL 문자열. BlurEffect 로 흐려진 배경(content)을 받아
//      SDF 라운드 박스 테두리에서 ① 바깥쪽 법선 방향 렌즈 굴절 ② 미세 색수차(R/G/B ±px)
//      ③ 좌상단 스펙큘러 프레넬 림 ④ 터치 지점 동심원 물결 리플 을 계산한다.
//  * [LiquidGlassShaderCache] — RenderEffect.createChainEffect(createRuntimeShaderEffect(shader, "content"), BlurEffect)
//      = 블러(안쪽) → 액체 굴절 셰이더(바깥쪽). 컴파일·적용 실패는 runCatching 으로 흡수해 null → BlurEffect 폴백.
//  * API 31~32(Android 12) 는 기존 BlurEffect(28dp), API 30(Android 11) 은 블러 없는 유리 틴트 폴백.
// ─────────────────────────────────────────────────────────────────────────────

/** 1.0.105 — AGSL 광학 액체 굴절 셰이더 소스 (Syntax·uniform·clamp 를 단위 테스트에서 검증) */
const val LIQUID_GLASS_AGSL: String = """
uniform shader content;
uniform float2 resolution;
uniform float2 touchPos;
uniform float rippleProgress;
uniform float cornerRadius;
uniform float refractionBand;
uniform float refractionStrength;
uniform float chromaticStrength;
uniform float specularStrength;
uniform float causticStrength;
// 1.0.111 — 라이트 모드(1.0)에서는 흰 가산광 대신 어두운 컨택트 음영으로 유리를 또렷이 보이게 한다
uniform float lightMode;

// SDF — 둥근 박스까지의 부호 거리 (안쪽 음수, 테두리 0)
float sdRoundedBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 fragCoord) {
    float2 res = max(resolution, float2(1.0));
    // 1.0.110 — Apple iOS 26 대각선 이원 광원: 좌상단 주 광원 + 우하단 반사 바운스
    float2 lightDir = normalize(float2(-0.6, -0.8));
    float2 bounceDir = normalize(float2(0.6, 0.8));
    float2 halfBox = res * 0.5;
    float2 p = fragCoord - halfBox;
    float radius = clamp(cornerRadius, 0.0, min(halfBox.x, halfBox.y));
    float2 box = max(halfBox - float2(1.0), float2(0.0));
    float d = sdRoundedBox(p, box, radius);

    // SDF 기울기 → 바깥쪽 법선 (수치 미분)
    float e = 1.0;
    float nx = sdRoundedBox(p + float2(e, 0.0), box, radius) - sdRoundedBox(p - float2(e, 0.0), box, radius);
    float ny = sdRoundedBox(p + float2(0.0, e), box, radius) - sdRoundedBox(p - float2(0.0, e), box, radius);
    float2 normal = normalize(float2(nx, ny) + float2(0.00001, 0.00001));

    // 1) 1.0.110 — Apple iOS 26 두꺼운 곡면 베벨 렌즈 (Thick Bevel Edge Refraction)
    //    1.0.116 — 사용자 지시: "뒷배경부분이 커지기만 하잖아 휘어져야지" · "늘어지거"
    //      → 중앙 확대(zoom 0.96~0.98)를 제거해 중앙은 1:1 그대로 통과시키고,
    //        테두리 베벨 구간에서만 pow(t, 3.0) 로 급격히 법선 굽힘(활처럼 휘는 베럴 굴절) + 접선 전단(늘어짐)을 준다.
    //    t = clamp(1 - edgeDist/band, 0, 1): 테두리 1 → 안쪽 0.
    float edgeDist = max(-d, 0.0);
    float band = max(refractionBand, 1.0);
    float edgeT = 1.0 - smoothstep(0.0, band, edgeDist);
    float t = clamp(1.0 - edgeDist / band, 0.0, 1.0);
    // NaN 보호 pow(max(t, 0.0001), 3.0) — steering 공식 pow(t, 3.0) 와 동일한 곡선 (t=0 → 1e-12 ≈ 0)
    float bend = pow(max(t, 0.0001), 3.0);
    float edgeCurve = bend;
    float zoom = 1.0;
    float lensCurve = bend * refractionStrength;
    // 법선(grad) 방향 베럴 굽힘 + 접선 방향 미세 전단(stretch/compress): 테두리를 지나는 직선·글자가 휘고 늘어난다
    float2 tangent = float2(-normal.y, normal.x);
    float tangentPos = dot(p, tangent) / max(length(halfBox), 1.0);
    float2 offset = normal * (lensCurve * band * 0.95)
                  + tangent * (tangentPos * bend * band * 0.30 * refractionStrength);

    // 2) 터치 물결 리플 — 터치 지점에서 동심원 굴절 파동이 퍼졌다 가라앉는다 (progress 0..1)
    float ripple = 0.0;
    if (rippleProgress > 0.0 && rippleProgress < 1.0) {
        float2 rp = fragCoord - touchPos;
        float dist = length(rp);
        float waveRadius = rippleProgress * max(res.x, res.y) * 0.95;
        // 1.0.119 — 더 넓고 잔잔한 파동 폭 + 스르르 사라지는 알파 페이드 아웃
        float waveWidth = 88.0 + 84.0 * rippleProgress;
        float ring = 1.0 - smoothstep(0.0, waveWidth, abs(dist - waveRadius));
        float fade = 1.0 - rippleProgress;
        ripple = ring * fade * fade * fade * fade * 0.82;
        float2 rippleDir = rp / max(dist, 0.001);
        offset += rippleDir * ripple * 7.5 * cos((dist - waveRadius) * 0.045);
    }

    // 3) 1.0.112 — 진짜 물리적 색분산(R/G/B 채널 픽셀 오프셋 · Edge-only Chromatic Dispersion)
    //    인위적으로 무지개 색을 칠하던 가산 프리즘(cos(angle + …))을 완전히 제거했다.
    //    굽힘이 가장 큰 외곽 베벨(edgeCurve > 0.12)에서만 R/G/B 채널을 굴절 방향으로 ±chroma 픽셀
    //    서로 다른 위치에서 실제로 샘플링한다 → 배경이 어둡고 무채색이면 순수하고 맑은 투명 유리로 보이고,
    //    밝은 글자·컬러가 굴절 베벨을 지나갈 때만 진짜 유리 렌즈처럼 자연스러운 색수차 번짐이 생긴다.
    float2 uv = halfBox + p * zoom + offset;
    float2 dir = normalize(offset + float2(0.00001, 0.00001));
    float edgeChroma = smoothstep(0.12, 0.75, edgeCurve);
    float chroma = chromaticStrength * edgeChroma;
    float2 uvR = clamp(uv + dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)));
    float2 uvG = clamp(uv, float2(0.5), max(res - float2(0.5), float2(0.5)));
    float2 uvB = clamp(uv - dir * chroma, float2(0.5), max(res - float2(0.5), float2(0.5)));
    half4 sR = content.eval(uvR);
    half4 sG = content.eval(uvG);
    half4 sB = content.eval(uvB);
    float r = float(sR.r);
    float g = float(sG.g);
    float b = float(sB.b);
    float a = float(sG.a);

    // 4) 대각선 이원 프레넬 스펙큘러 림 (Dual-Corner Specular)
    //    좌상단 주 광원(-0.6,-0.8)의 얇고 선명한 흰색 유리 엣지 + 우하단 반사 바운스(0.6,0.8) 림
    float rimLit = clamp(dot(normal, lightDir), 0.0, 1.0);
    float bounceLit = clamp(dot(normal, bounceDir), 0.0, 1.0);
    float spec = pow(max(rimLit, 0.0001), 5.0) * edgeT;
    float bounceSpec = pow(max(bounceLit, 0.0001), 5.0) * edgeT * 0.55;
    float sheen = edgeT * edgeT * 0.025;
    // 4b) 테두리 바로 안쪽 미세 깊이 음영 (refraction thickness shadow) — 두꺼운 유리 덩어리가 공중에 붕 뜬 입체감
    float rimShadow = (1.0 - smoothstep(0.0, band * 0.55, edgeDist)) * smoothstep(0.0, band * 0.14, edgeDist);
    float glassShade = 1.0 - rimShadow * 0.30;
    // 1.0.111 — 라이트 모드: 흰 배경 위에서 사라지던 유리를 외곽 베벨 컨택트 음영 + 어두운 프리즘 림으로 또렷이 보이게
    float lightContact = lightMode * (rimShadow * 0.42 + edgeCurve * 0.16);
    glassShade = glassShade * (1.0 - lightContact);

    // 5) 1.0.106 — 터치 물결의 맑은 흰색 스펙큘러 코스틱 링 (white caustic ring):
    //    물결이 퍼지는 좁은 띠에 하얀 빛이 뚝게 번쩍이며 물방울이 일렁이는 느낌을 준다.
    float caustic = 0.0;
    if (rippleProgress > 0.0 && rippleProgress < 1.0) {
        float2 cp = fragCoord - touchPos;
        float cd = length(cp);
        float cRadius = rippleProgress * max(res.x, res.y) * 0.95;
        // 1.0.119 — 코스틱 링도 더 넓고 천천히 스러지게
        float cBand = 26.0 + 44.0 * rippleProgress;
        float cRing = 1.0 - smoothstep(0.0, cBand, abs(cd - cRadius));
        float cFade = 1.0 - rippleProgress;
        caustic = cRing * max(cFade, 0.0) * max(cFade, 0.0) * causticStrength * 0.9;
    }

    // 6) 무채색 가산광 — 림(좌상단 + 우하단 바운스)·코스틱 모두 흰빛만 더한다 (R=G=B)
    float addLight = ((spec + bounceSpec) * specularStrength + sheen) * max(a, 0.2) + caustic * 0.72;
    float outA = clamp(a + caustic * 0.45 + (spec + bounceSpec) * specularStrength * 0.22, 0.0, 1.0);
    // 1.0.112 — 인위적 무지개 가산광 없음: 굴절된 실제 R/G/B 샘플 + 무채색 림광만으로 합성한다
    // 라이트 모드에서는 흰색 가산광을 거의 끄고(흰 배경에서 안 보임) 어두운 컨택트 음영·굴절이 유리를 보여 준다
    float lightOut = addLight * (1.0 - lightMode * 0.85);
    return half4(
        clamp(r * glassShade + lightOut, 0.0, outA),
        clamp(g * glassShade + lightOut, 0.0, outA),
        clamp(b * glassShade + lightOut, 0.0, outA),
        outA
    );
}
"""

/**
 * 1.0.105 — 터치 물결 리플 상태 (상단 유리 바·하단 컴포저 공용).
 * [touch] 는 노드 로컬 px, [progress] 는 0..1 (0 또는 1 이면 비활성).
 */
class LiquidRippleState internal constructor() {
    var touch by mutableStateOf(Offset.Zero)
        internal set
    var progress by mutableFloatStateOf(0f)
        internal set
    internal var trigger by mutableIntStateOf(0)

    /** 터치 지점에서 물결을 시작한다. */
    fun start(position: Offset) {
        touch = position
        progress = 0.001f
        trigger++
    }
}

@Composable
fun rememberLiquidRippleState(): LiquidRippleState = remember { LiquidRippleState() }

/**
 * 1.0.105 — 터치 물결 진행도(0→1, [LiquidGlassTokens.RIPPLE_MS] 520ms EaseOut)를 [state] 에 기록한다.
 * Reduce Motion 이면 물결을 켜지 않는다(정적 렌즈 굴절만 유지).
 */
@Composable
fun LiquidRippleAnimator(state: LiquidRippleState) {
    val reduce = rememberReduceMotion()
    val anim = remember { Animatable(0f) }
    LaunchedEffect(state.trigger, reduce) {
        if (state.trigger <= 0 || reduce) {
            state.progress = 0f
            return@LaunchedEffect
        }
        anim.snapTo(0.001f)
        state.progress = 0.001f
        // 1.0.119 [B-4] — 1050ms 여유로운 진행 · CubicBezier(0.16, 0.84, 0.28, 1.0) 부드러운 감쇠
        anim.animateTo(1f, tween(LiquidGlassTokens.RIPPLE_MS, easing = LiquidGlassTokens.RIPPLE_EASE)) {
            state.progress = value
        }
        state.progress = 1f
    }
}

/**
 * 1.0.105 — 유리 바·컴포저 터치 좌표를 [state] 로 흘려 물결 리플을 시작한다.
 * PointerEventPass.Initial 에서 **관찰만** 하고 이벤트를 소비하지 않으므로 버튼 클릭·입력 포커스가 그대로 동작한다.
 */
fun Modifier.liquidTouchRipple(state: LiquidRippleState, enabled: Boolean = true): Modifier =
    if (!enabled) this else this.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            state.start(down.position)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        }
    }

/**
 * 1.0.105 — API 33+(Android 13) AGSL RuntimeShader 광학 액체 굴절 효과 캐시.
 *   BlurEffect(28dp) 로 흐린 배경을 content 셰이더로 받아 → SDF 렌즈 굴절 · 미세 색수차 · 스펙큘러 프레넬 림 · 터치 물결 리플.
 *   RenderEffect.createChainEffect(shaderEffect, blurEffect) = 블러(안쪽) → 셰이더(바깥쪽).
 *   RuntimeShader 생성·컴파일·적용 실패는 runCatching 으로 흡수해 null → 호출부가 기존 BlurEffect 로 안전 폴백(크래시 금지).
 */
/**
 * 1.0.121 — GPU 렉 최적화(효과 0% 축소 없음): 굴절 셰이더 캐시 키 정규화 순수 함수들.
 *  - px uniform 은 0.5px 격자로 양자화해 서브픽셀 크기 흔들림(538.6667 ↔ 538.6666)으로 인한 RenderEffect 재생성을 막는다.
 *  - rippleProgress 가 0 또는 1(정적 상태)이면 AGSL 셰이더가 터치를 쓰지 않으므로 touchPos·rippleProgress 를 0 으로 통일한다.
 *  - 리플이 실제로 도는 동안(0 < p < 1)에만 터치 좌표·진행도(1/64 격자)를 키에 반영한다.
 */
internal fun liquidGlassQuantizePx(v: Float): Float = kotlin.math.round(v * 2f) / 2f
internal fun liquidGlassQuantizeProgress(v: Float): Float = kotlin.math.round(v.coerceIn(0f, 1f) * 64f) / 64f
internal fun liquidGlassRippleActive(progress: Float): Boolean = progress > 0f && progress < 1f

/** 1.0.121 — [LensKey] 에 들어갈 정규화된 키 값 10개(blur, w, h, corner, touchX, touchY, ripple, band, chromatic, lightMode) */
internal fun liquidGlassNormalizeKey(
    blurRadiusPx: Float,
    widthPx: Float,
    heightPx: Float,
    cornerRadiusPx: Float,
    touchX: Float,
    touchY: Float,
    rippleProgress: Float,
    refractionBandPx: Float,
    chromaticPx: Float,
    lightMode: Float = 0f,
): FloatArray {
    val active = liquidGlassRippleActive(rippleProgress)
    return floatArrayOf(
        liquidGlassQuantizePx(blurRadiusPx),
        liquidGlassQuantizePx(widthPx).coerceAtLeast(1f),
        liquidGlassQuantizePx(heightPx).coerceAtLeast(1f),
        liquidGlassQuantizePx(cornerRadiusPx).coerceAtLeast(0f),
        if (active) liquidGlassQuantizePx(touchX) else 0f,
        if (active) liquidGlassQuantizePx(touchY) else 0f,
        if (active) liquidGlassQuantizeProgress(rippleProgress) else 0f,
        liquidGlassQuantizePx(refractionBandPx),
        liquidGlassQuantizePx(chromaticPx),
        lightMode,
    )
}

class LiquidGlassShaderCache internal constructor() {
    /** 1.0.109 — 직전 호출과 굴절에 영향을 주는 모든 입력이 같으면 캐시를 재사용한다 (정적 버튼 0 오버헤드) */
    private data class LensKey(
        val blurRadiusPx: Float,
        val widthPx: Float,
        val heightPx: Float,
        val cornerRadiusPx: Float,
        val touchX: Float,
        val touchY: Float,
        val rippleProgress: Float,
        val refractionBandPx: Float,
        val chromaticPx: Float,
        /** 1.0.111 — 라이트 모드(1f)에서는 흰 가산광 대신 어두운 컨택트 음영으로 유리를 보이게 한다 */
        val lightMode: Float,
    )

    private var shader: RuntimeShader? = null
    private var chain: androidx.compose.ui.graphics.RenderEffect? = null
    private var lastKey: LensKey? = null
    private var failed = false

    /**
     * 1.0.121 — 같은 정규화 키의 RenderEffect 재사용 메모(작은 LRU). 리플이 끝나 되돌아오거나
     * 화면 크기가 미세하게 흔들려도 이전에 만든 체인을 그대로 다시 쓴다 (GPU/GC 부하 감소).
     */
    private val memo = object : LinkedHashMap<LensKey, androidx.compose.ui.graphics.RenderEffect>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LensKey, androidx.compose.ui.graphics.RenderEffect>?): Boolean =
            size > MEMO_LIMIT
    }

    /** 1.0.109 — RenderEffect 를 실제로 새로 만든 횟수 (같은 키면 재생성하지 않는다) */
    internal var rebuildCount: Int = 0
        private set
    /** 1.0.121 — 메모에서 RenderEffect 를 그대로 재사용한 횟수 */
    internal var reuseCount: Int = 0
        private set
    /** 1.0.121 — 지금까지 메모에 보관한 서로 다른 정적 키 개수 (진단용) */
    internal fun memoSize(): Int = memo.size

    companion object {
        /** 1.0.121 — RenderEffect 메모 상한 (서로 다른 크기·모양의 유리 요소 대비) */
        const val MEMO_LIMIT = 24
    }

    fun effect(
        blurRadiusPx: Float,
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        touchX: Float,
        touchY: Float,
        rippleProgress: Float,
        refractionBandPx: Float,
        chromaticPx: Float,
        lightMode: Float = 0f,
    ): androidx.compose.ui.graphics.RenderEffect? {
        if (failed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        // 1.0.121 — GPU 렉 최적화: px 양자화 + 정적 상태(리플 비활성) 터치/진행도 무시로 정규화 키 생성
        val n = liquidGlassNormalizeKey(
            blurRadiusPx = blurRadiusPx,
            widthPx = widthPx,
            heightPx = heightPx,
            cornerRadiusPx = cornerRadiusPx,
            touchX = touchX,
            touchY = touchY,
            rippleProgress = rippleProgress,
            refractionBandPx = refractionBandPx,
            chromaticPx = chromaticPx,
            lightMode = lightMode,
        )
        val key = LensKey(
            blurRadiusPx = n[0],
            widthPx = n[1],
            heightPx = n[2],
            cornerRadiusPx = n[3],
            touchX = n[4],
            touchY = n[5],
            rippleProgress = n[6],
            refractionBandPx = n[7],
            chromaticPx = n[8],
            lightMode = lightMode,
        )
        // 1.0.109 — 캐시 키 검증: 모든 입력이 직전과 똑같으면 이미 만든 RenderEffect 를 그대로 반환.
        //   정적 버튼은 크기가 확정된 뒤 딱 1회만 재생성해 0 오버헤드, 리플 애니메이션 중엔 매 프레임 갱신된다.
        val cached = chain
        if (cached != null && key == lastKey) return cached
        // 1.0.121 — 정규화 키가 예전에 만든 것과 같으면 새로 만들지 않고 메모에서 그대로 재사용
        val memorized = memo[key]
        if (memorized != null) {
            chain = memorized
            lastKey = key
            reuseCount++
            return memorized
        }
        return runCatching {
            val s = shader ?: RuntimeShader(LIQUID_GLASS_AGSL).also { shader = it }
            // 1.0.109 치명 버그 수정 — createRuntimeShaderEffect(shader, "content") 는 **호출 시점의 uniform 값을 스냅샷**한다.
            //   그래서 반드시 모든 setFloatUniform 을 먼저 호출하고, 그 다음에 createRuntimeShaderEffect / createChainEffect 를 만든다.
            //   (1.0.108 까지는 RenderEffect 를 먼저 만든 뒤 uniform 을 넣어 전부 0 인 채로 굴절이 0% 작동했다)
            s.setFloatUniform("resolution", key.widthPx, key.heightPx)
            s.setFloatUniform("touchPos", key.touchX, key.touchY)
            s.setFloatUniform("rippleProgress", key.rippleProgress)
            s.setFloatUniform("cornerRadius", key.cornerRadiusPx)
            s.setFloatUniform("refractionBand", key.refractionBandPx)
            s.setFloatUniform("refractionStrength", LiquidGlassTokens.REFRACTION_STRENGTH)
            s.setFloatUniform("chromaticStrength", key.chromaticPx)
            s.setFloatUniform("specularStrength", LiquidGlassTokens.SPECULAR_RIM_STRENGTH)
            s.setFloatUniform("causticStrength", LiquidGlassTokens.CAUSTIC_RING_STRENGTH)
            // 1.0.112 — 인위적 무지개 프리즘 uniform 제거: 실제 R/G/B 픽셀 오프셋 색분산(chromaticStrength)만 사용
            // 라이트 모드 유리 가시성 (흰 가산광 끄고 어두운 컨택트 음영)
            s.setFloatUniform("lightMode", key.lightMode)
            // 모든 uniform 설정이 끝난 뒤에야 RenderEffect 스냅샷을 만든다!
            val shaderEffect = android.graphics.RenderEffect.createRuntimeShaderEffect(s, "content")
            // 1.0.109 — blurRadiusPx <= 0.5f 이면 블러 없이 순수 셰이더 효과만, > 0.5f 이면 BlurEffect 체인으로 적용
            val effect = if (key.blurRadiusPx > 0.5f) {
                val blur = android.graphics.RenderEffect.createBlurEffect(
                    key.blurRadiusPx, key.blurRadiusPx, android.graphics.Shader.TileMode.CLAMP,
                )
                android.graphics.RenderEffect.createChainEffect(shaderEffect, blur)
            } else shaderEffect
            val composed = effect.asComposeRenderEffect()
            chain = composed
            lastKey = key
            memo[key] = composed
            rebuildCount++
            composed
        }.onFailure {
            android.util.Log.w("LiquidGlass", "AGSL compile/apply failed", it)
            failed = true
        }.getOrNull()
    }
}

/**
 * 1.0.110 — Apple iOS 26 두꺼운 베벨 렌즈 밴드(px) (순수 Kotlin, 단위 테스트 대상).
 *  - 버튼 최소 변의 [LiquidGlassTokens.REFRACTION_BAND_RATIO](22%)을 기준으로 하되
 *  - 최소 16dp([minPx]) · 최대 24dp([nominalPx]) · 그리고 절대 버튼 반높이의 42%([maxRatio])를 넘지 않는다.
 *  → 작은 원형 버튼(44dp)은 바깥 20~35% 구간(약 0.42 × 半높이)에만 베벨이 생겨 중앙이 맑게 남는다.
 */
fun refractionBandPx(sizeMinPx: Float, nominalPx: Float, minPx: Float, maxRatio: Float): Float {
    if (sizeMinPx <= 0f) return 0f
    val ratioBand = sizeMinPx * LiquidGlassTokens.REFRACTION_BAND_RATIO
    val bounded = ratioBand.coerceIn(minPx.coerceAtMost(nominalPx), nominalPx)
    return minOf(bounded, sizeMinPx * 0.5f * maxRatio)
}

/**
 * 1.0.116 — [shape] 에서 실제 모서리 반경(px)을 읽는다 (순수 Kotlin · 단위 테스트 대상).
 *  - RoundedCornerShape / CircleShape 등 [CornerBasedShape] → topStart CornerSize 를 실제 크기·밀도로 px 변환
 *  - 모서리 정보가 없는 shape → 필(반지름 = minDimension / 2)로 본다
 *  → glassBackdropBlur 의 AGSL 셰이더 SDF 가 실제 박스 모서리 반경과 일치해 굴절 베벨이 어긋나지 않는다.
 */
fun Shape.resolveCornerRadiusPx(size: Size, density: Density): Float {
    val corner = (this as? CornerBasedShape)?.topStart ?: return size.minDimension * 0.5f
    return corner.toPx(size, density).coerceAtLeast(0f)
}

/**
 * 1.0.121 — GPU 렉 최적화: glassBackdropBlur 가 프레임마다 새로 만들던 Outline·클립 Path 를
 * 크기·모양이 바뀔 때만 다시 만들고 재사용한다 (효과·모양은 100% 동일).
 */
internal class GlassClipCache {
    private var w = -1f
    private var h = -1f
    private var shapeRef: Shape? = null
    private val path = Path()
    private var outline: androidx.compose.ui.graphics.Outline? = null

    /** [shape] 의 클립 Path — 화면 밖/0 크기면 null 을 돌려 굴절·블러 패스를 아예 타지 않게 한다 */
    fun clipFor(shape: Shape, size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: Density): Path? {
        if (size.width <= 0f || size.height <= 0f) return null
        if (size.width == w && size.height == h && shapeRef === shape) return path
        val o = shape.createOutline(size, layoutDirection, density)
        path.rewind()
        path.addOutline(o)
        outline = o
        w = size.width
        h = size.height
        shapeRef = shape
        return path
    }
}

/**
 * 1.0.104 — 플로팅 유리 바 뒤에 까는 **실시간 블러 레이어**. [liquidGlass] 보다 먼저 체인에 붙인다.
 * ( drawBehind → 블러 레이어 → liquidGlass 의 반투명 틴트 → 글자·아이콘 → 스펙큘러·림 순서 )
 * 배경 소스와 자기 자신의 루트 좌표 차이만큼 옮겨 그려 스크롤 위치와 정확히 일치한다.
 * 1.0.105 — API 33+ 에서는 블러 뒤에 AGSL RuntimeShader 액체 굴절(렌즈 왜곡 · 색수차 · 스펙큘러 림 · 터치 리플)을 체인한다.
 *           API 31~32 는 BlurEffect(28dp) 폴백, API 30 은 블러/굴절 없는 유리 틴트 폴백.
 */
@Composable
fun Modifier.glassBackdropBlur(
    state: BackdropBlurState,
    shape: Shape,
    blurRadius: Dp = LiquidGlassTokens.GLASS_BLUR_RADIUS,
    /** 1.0.105 — API 33+ AGSL 광학 액체 굴절 사용 (기본 true) */
    liquidRefraction: Boolean = true,
    /** 1.0.105 — 유리 모서리 반경(px 계산용). null 이면 [shape](RoundedCornerShape 등)에서 실제 반경을 읽는다 (1.0.116) */
    cornerRadius: Dp? = null,
    /** 1.0.105 — 터치 물결 리플 상태 */
    ripple: LiquidRippleState? = null,
): Modifier {
    val effectLayer = rememberGraphicsLayer()
    var effectOrigin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }
    // 1.0.108 — AGSL 굴절 모드는 가벼운 렌즈 블러(REFRACTION_BLUR_RADIUS = 6dp)만 쓴다.
    //          기존엔 28dp 로 완전히 뭉갠 배경을 굴절시켜 회색 덩어리만 보였고, 굴절이 눈에 전혀 안 보였다.
    val refractionBlurPx = with(density) { LiquidGlassTokens.REFRACTION_BLUR_RADIUS.toPx() }
    // 1.0.110 — 베벌 밴드 상한(24dp)·하한(16dp) 토큰(px). 실제 밴드는 그리기 시점의 버튼 크기로 비율 계산한다.
    val bandNominalPx = with(density) { LiquidGlassTokens.REFRACTION_BAND.toPx() }
    val bandMinPx = with(density) { LiquidGlassTokens.REFRACTION_BAND_MIN.toPx() }
    val blurEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    // 1.0.111 — 라이트 모드에서도 유리가 실제로 보이도록 셰이더에 lightMode 전달
    val lightModeValue = if (NexusColors.isDark) 0f else 1f
    val reduce = rememberReduceMotion()
    // 1.0.105 — API 33+ AGSL RuntimeShader 캐시 (생성·컴파일 실패 시 null → BlurEffect 폴백)
    val shaderCache = remember { LiquidGlassShaderCache() }
    // 1.0.121 — GPU 렉 최적화: 클립 Path·Outline 재사용 캐시 (프레임마다 Path 할당 제거)
    val clipCache = remember { GlassClipCache() }
    return this
        .onGloballyPositioned { effectOrigin = it.positionInRoot() }
        .drawBehind {
            // 1.0.121 — 화면 밖·0 크기(IntSize.Zero)·비가시 요소는 굴절/블러 레이어 기록·셰이더 패스를 아예 타지 않는다
            if (size.width <= 0f || size.height <= 0f) return@drawBehind
            val clip = clipCache.clipFor(shape, size, layoutDirection, this) ?: return@drawBehind
            val dx = state.origin.x - effectOrigin.x
            val dy = state.origin.y - effectOrigin.y
            // 1.0.110 — 두께 20~35% 베벌 렌즈 밴드: 버튼 최소 변의 22% · 최소 16dp · 최대 버튼 반높이의 42%
            val bandPx = refractionBandPx(
                sizeMinPx = size.minDimension,
                nominalPx = bandNominalPx,
                minPx = bandMinPx,
                maxRatio = LiquidGlassTokens.REFRACTION_BAND_MAX_RATIO,
            )
            // 1) 배경 소스 레이어를 같은 자리에 그대로 기록
            effectLayer.record {
                translate(left = dx, top = dy) { drawLayer(state.layer) }
            }
            if (blurEnabled) {
                // 1.0.116 — cornerRadius 가 null 이어도 shape 의 실제 모서리 반경(px)을 읽어 셰이더 SDF 와 정확히 맞춘다.
                //   (1.0.115 까지는 null 이면 필(반높이) 반경으로 넘겨 18~22dp 둥근 카드의 굴절 밴드가 모서리와 어긋났다)
                val resolvedCornerPx = cornerRadius?.let { with(density) { it.toPx() } }
                    ?: shape.resolveCornerRadiusPx(size, this)
                // 2) Android 13+(API 33+) — 블러 + AGSL 액체 굴절 체인 (실패하면 null → 아래 BlurEffect 폴백)
                val liquidEffect = if (liquidRefraction) {
                    shaderCache.effect(
                        blurRadiusPx = refractionBlurPx,
                        widthPx = size.width,
                        heightPx = size.height,
                        cornerRadiusPx = resolvedCornerPx,
                        touchX = ripple?.touch?.x ?: 0f,
                        touchY = ripple?.touch?.y ?: 0f,
                        rippleProgress = if (reduce) 0f else (ripple?.progress ?: 0f),
                        refractionBandPx = bandPx,
                        chromaticPx = LiquidGlassTokens.CHROMATIC_STRENGTH_PX,
                        lightMode = lightModeValue,
                    )
                } else null
                if (liquidEffect != null) {
                    // 2a) Android 13+ — createRuntimeShaderEffect("content") ← createChainEffect ← BlurEffect
                    effectLayer.renderEffect = liquidEffect
                } else {
                    // 2b) API 31~32(Android 12) · Reduce Motion · 셰이더 실패 — 기존 28dp BlurEffect 폴백
                    effectLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                }
                clipPath(clip) { drawLayer(effectLayer) }
            }
        }
}

/**
 * 1.0.106 —**Clear Water Drop** 오브 (1.0.104 4색 회전 리본 전면 제거).
 *  화면 중앙에 맺힌 무치색 투명 물방울:
 *   - 여러 하모닉 sin/cos 으로 외곽선 자체가 천천히 출렁이는 유기적 물방울 Path([waterDropRadiusScale])
 *   - 투명한 실버-화이트 내부 굴절 그라데이션 + 상단 좌상단 날카로운 물 광택(스펙큘러 점 · 초승달 아크) + 하단 반사광(caustic arc)
 *   - 주기적으로 바깥으로 퍼지며 사라지는 동심원 수면 파동(ripple ring) 2겹
 *   - 터치하면 출렁 — 누르면 젤리처럼 찌그러졌다 LowBouncy 스프링으로 탄력 복원 (터치를 소비하지 않아 클릭을 막지 않는다)
 *   - 호흡 스케일(1.0 ↔ 1.05) — Reduce Motion 이면 정지 구도
 */
@Composable
fun LiquidResonanceOrb(
    modifier: Modifier = Modifier,
    size: Dp = LiquidGlassTokens.ORB_SIZE,
    busy: Boolean = false,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val drift = rememberInfiniteTransition(label = "orbDrift")
    val phase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (busy) 5200 else 9000, easing = LinearEasing)),
        label = "orbPhase",
    )
    val breath by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "orbBreath",
    )
    val ripplePhase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3600, easing = LinearEasing)),
        label = "orbRipplePhase",
    )
    val t = orbPhase(reduce, phase)
    val pulse = orbPulseScale(reduce, breath)
    // 1.0.106 — 터치하면 출렁: squeeze 1(눌림) → 0(LowBouncy 스프링 오버슈트 복원)
    val squeeze = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val dark = palette.dark
    Canvas(
        modifier.size(size)
            .pointerInput(reduce) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!reduce) {
                        scope.launch {
                            squeeze.snapTo(1f)
                            squeeze.animateTo(0f, spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = pulse * orbSquashScaleX(squeeze.value)
                scaleY = pulse * orbSquashScaleY(squeeze.value)
            }
    ) {
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val r = this.size.minDimension / 2f
        val dropR = r * 0.74f
        // 1) 바깥 은은한 무치색 수면 블룸
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = if (dark) 0.10f else 0.30f),
                    0.55f to Color.White.copy(alpha = if (dark) 0.05f else 0.16f),
                    1f to Color.Transparent,
                ),
                center = c,
                radius = r * 1.5f,
            ),
            radius = r * 1.5f,
            center = c,
        )
        // 2) 동심원 수면 파동 2겹 — 물방울 바깥으로 퍼지며 사라진다
        if (!reduce) {
            repeat(LiquidGlassTokens.ORB_RIPPLE_RINGS) { i ->
                val p = (ripplePhase + i * 0.5f) % 1f
                drawCircle(
                    color = Color.White.copy(alpha = orbRippleRingAlpha(p)),
                    radius = r * orbRippleRingScale(p),
                    center = c,
                    style = Stroke(width = r * 0.022f),
                )
            }
        }
        // 3) 유기적 물방울 외곽선 — 여러 하모닉 sin/cos 으로 외곽선 자체가 천천히 출렁인다
        val dropPath = Path()
        val steps = 72
        for (i in 0..steps) {
            val ang = i / steps.toFloat() * 2f * PI.toFloat()
            val rr = dropR * waterDropRadiusScale(ang, t, 1f, reduce)
            val x = c.x + cos(ang) * rr
            val y = c.y + sin(ang) * rr
            if (i == 0) dropPath.moveTo(x, y) else dropPath.lineTo(x, y)
        }
        dropPath.close()
        // 4) 투명한 실버-화이트 내부 굴절 그라데이션
        drawPath(
            path = dropPath,
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = if (dark) 0.16f else 0.62f),
                    0.42f to palette.cyan.copy(alpha = if (dark) 0.10f else 0.26f),
                    0.78f to palette.appleBlue.copy(alpha = if (dark) 0.18f else 0.34f),
                    1f to Color.White.copy(alpha = if (dark) 0.34f else 0.80f),
                ),
                center = Offset(c.x - dropR * 0.24f, c.y - dropR * 0.28f),
                radius = dropR * 1.55f,
            ),
        )
        // 5) 물 표면 장력 림(외곽선)
        drawPath(
            path = dropPath,
            color = Color.White.copy(alpha = if (dark) 0.62f else 0.92f),
            style = Stroke(width = r * 0.028f),
        )
        // 6) 상단 좌측 날카로운 물 광택 — 초승달 아크 + 스펙큘러 점
        drawArc(
            color = Color.White.copy(alpha = if (dark) 0.55f else 0.92f),
            startAngle = 198f,
            sweepAngle = 74f,
            useCenter = false,
            topLeft = Offset(c.x - dropR * 0.72f, c.y - dropR * 0.72f),
            size = Size(dropR * 1.44f, dropR * 1.44f),
            style = Stroke(width = r * 0.05f),
        )
        drawCircle(
            color = Color.White.copy(alpha = if (dark) 0.88f else 0.96f),
            radius = r * 0.055f,
            center = Offset(c.x - dropR * 0.34f, c.y - dropR * 0.42f),
        )
        // 7) 하단 반사광(caustic arc)
        drawArc(
            color = Color.White.copy(alpha = if (dark) 0.30f else 0.55f),
            startAngle = 32f,
            sweepAngle = 116f,
            useCenter = false,
            topLeft = Offset(c.x - dropR * 0.78f, c.y - dropR * 0.78f),
            size = Size(dropR * 1.56f, dropR * 1.56f),
            style = Stroke(width = r * 0.045f),
        )
    }
}

/** 1.0.106 — 사용자 말풍선 유리 그라데이션 틴트(무치색: 다크 White 0.14→0.08 · 라이트 Black 0.86→0.92). */
@Composable
fun userBubbleGradientBrush(palette: LiquidGlassPalette = liquidGlassPalette(NexusColors.isDark)): Brush =
    Brush.linearGradient(
        colors = userBubbleGradientColors(palette),
        start = Offset.Zero,
        end = Offset(900f, 900f),
    )

/**
 * 1.0.106 — 누르면 물방울 스쿼시(scaleX 1.03 / scaleY 0.91)로 쫀득하게 찌그러졌다가
 * LowBouncy / MediumLow 스프링 오버슈트로 탄력 복원한다.
 * [onClick] 을 넘기면 표준 clickable(리플 없음)을 함께 붙여 준다. clickable 을 scale 바깥(먼저)에 둬 누를 때 탭이 취소되지 않는다.
 */
@Composable
fun Modifier.liquidPress(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val reduce = rememberReduceMotion()
    val active = pressed && enabled && !reduce
    val sx by animateFloatAsState(
        targetValue = if (active) LiquidGlassTokens.PRESS_SCALE_X else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "liquidPressSx",
    )
    val sy by animateFloatAsState(
        targetValue = if (active) LiquidGlassTokens.PRESS_SCALE_Y else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "liquidPressSy",
    )
    val clickableMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
    } else Modifier
    return this.then(clickableMod).graphicsLayer {
        scaleX = sx
        scaleY = sy
    }
}

/** 1.0.106 — 스크롤 속도 상태(px/ms) — 상단바·컴포저·이슬 물방울의 반을 상태가 된다. */
class ScrollVelocityState internal constructor() {
    var velocity by mutableFloatStateOf(0f)
        internal set
    fun push(pxPerMs: Float) { velocity = pxPerMs }
    fun reset() { velocity = 0f }
}

@Composable
fun rememberScrollVelocityState(): ScrollVelocityState = remember { ScrollVelocityState() }

/**
 * 1.0.106 — LazyColumn 스크롤 속도를 [state] 에 흘려보낸다(스크롤 중에만 매 프레임 측정 · 멈추면 0).
 * 유리 바 수직 패럴랙스/압축과 화면 이슬 물방울의 미세한 흔들림을 살아 있게 만든다.
 */
@Composable
fun ScrollVelocityTracker(listState: androidx.compose.foundation.lazy.LazyListState, state: ScrollVelocityState) {
    LaunchedEffect(listState, state) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) {
                state.reset()
                return@collect
            }
            var prevIndex = listState.firstVisibleItemIndex
            var prevOffset = listState.firstVisibleItemScrollOffset
            var prevTime = 0L
            while (listState.isScrollInProgress) {
                val now = withFrameNanos { it }
                val idx = listState.firstVisibleItemIndex
                val off = listState.firstVisibleItemScrollOffset
                if (prevTime > 0L) {
                    val dtMs = ((now - prevTime) / 1_000_000f).coerceAtLeast(0.5f)
                    val deltaPx = (idx - prevIndex) * 1000f + (off - prevOffset)
                    val v = (deltaPx / dtMs).coerceIn(-40f, 40f)
                    state.push(v)
                }
                prevIndex = idx
                prevOffset = off
                prevTime = now
            }
            state.reset()
        }
    }
}

/**
 * 컴포저(Pill)가 AI 응답/작업 중([active])일 때만 테두리를 따라 360° 회전하는 Conic Gradient 빔(1.5dp).
 * 평상시에는 animateFloatAsState 로 부드럽게 사라지고 얇은 헤어라인만 남는다. Reduce Motion 이면 회전 없이 정지 빔.
 */
@Composable
fun Modifier.composerBeam(
    active: Boolean,
    shape: Shape,
    strokeWidth: Dp = LiquidGlassTokens.BEAM_STROKE,
): Modifier {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val beam by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(420, easing = NexusMotion.EaseOut),
        label = "composerBeamAlpha",
    )
    val spin = rememberInfiniteTransition(label = "composerBeamSpin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing)),
        label = "composerBeamAngle",
    )
    val colors = composerBeamColors(palette)
    // 1.0.121 — GPU 렉 최적화: 회전 빔 색상 IntArray 를 매 프레임 map/toIntArray 로 만들지 않고 캐시
    val beamColorInts = remember(colors) { colors.map { it.toArgb() }.toIntArray() }
    val hairline = palette.hairline
    return this.drawWithContent {
        drawContent()
        val outline = shape.createOutline(size, layoutDirection, this)
        val w = strokeWidth.toPx()
        // 평상시 얇은 헤어라인
        drawOutline(outline, hairline.copy(alpha = hairline.alpha * (1f - 0.6f * beam)), style = Stroke(w * 0.45f))
        if (beam > 0.01f) {
            val center = Offset(size.width / 2f, size.height / 2f)
            // 1.0.107 — 테두리(outline)는 절대 회전하지 않고 제자리에 고정한 채, SweepGradient Shader 의 localMatrix 만 회전한다.
            //   (기존 rotate { drawOutline(outline) } 은 캡슐 도형 자체를 프로펠러처럼 돌려 빔이 틀 밖으로 튀어나갔다)
            val matrix = android.graphics.Matrix().apply {
                setRotate(if (reduce) 0f else angle, center.x, center.y)
            }
            val shader = android.graphics.SweepGradient(center.x, center.y, beamColorInts, null).apply {
                setLocalMatrix(matrix)
            }
            val brush = ShaderBrush(shader)
            val outlinePath = Path().apply { addOutline(outline) }
            // 1.0.107 — 빔·글로우를 테두리 안쪽으로 clip 해 어떤 캡슐 크기·비율·모양에서도 테두리 밖으로 1px도 삐져나가지 않게 한다
            clipPath(outlinePath) {
                // 1.0.104 — 바깥 글로우(alpha 0.35): 빔을 따라 번지는 네온-글래스 광채
                drawOutline(outline, brush, alpha = beam * LiquidGlassTokens.BEAM_GLOW_ALPHA, style = Stroke(w * 3.4f))
                drawOutline(outline, brush, alpha = beam * LiquidGlassTokens.BEAM_GLOW_ALPHA * 0.7f, style = Stroke(w * 2.1f))
                // 본체 빔
                drawOutline(outline, brush, alpha = beam, style = Stroke(w))
            }
        }
    }
}

/**
 * 좌→우로 흐르는 선형 그라데이션 쉬머 + 맥동하는 작은 원형 인디케이터.
 * 기존 3개 점 바운스 대신 Apple Intelligence 느낌의 차분한 '생각 중' 표시.
 */
@Composable
fun ThinkingShimmerText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = NexusColors.Dim),
    showIndicator: Boolean = true,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    val shimmer = rememberInfiniteTransition(label = "thinkingShimmer")
    val phase by shimmer.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "shimmerPhase",
    )
    val base = if (style.color == Color.Unspecified) palette.textDim else style.color
    val highlight = palette.textPrimary
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (showIndicator) {
            PulsingDot(color = palette.appleBlue, size = 8.dp)
            Spacer(Modifier.width(6.dp))
        }
        if (reduce) {
            Text(text, style = style.copy(color = base), maxLines = 1)
        } else {
            val spanPx = with(LocalDensity.current) { 720.dp.toPx() }
            val center = (-0.2f + 1.4f * phase) * spanPx
            val brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to base,
                    0.36f to base,
                    0.5f to highlight,
                    0.64f to base,
                    1f to base,
                ),
                start = Offset(center - spanPx * 0.5f, 0f),
                end = Offset(center + spanPx * 0.5f, 0f),
            )
            Text(text, style = style.copy(brush = brush), maxLines = 1)
        }
    }
}

@Composable
private fun PulsingDot(color: Color, size: Dp = 8.dp) {
    val reduce = rememberReduceMotion()
    val pulse = rememberInfiniteTransition(label = "pulseDot")
    val t by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulseT",
    )
    val p = if (reduce) 0.55f else t
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f
        drawCircle(color.copy(alpha = 0.16f + 0.22f * p), radius = r * (0.80f + 0.20f * p))
        drawCircle(color, radius = r * (0.34f + 0.16f * p))
    }
}

/**
 * 새 말풍선 액체 등장 모션 — 페이드 + 상승(22dp → 0dp) + 스케일(0.94f → 1f) LowBouncy 스프링 바운스.
 * [key] 가 바뀌면 다시 시작한다. Reduce Motion 이면 즉시 최종 상태.
 */
@Composable
fun Modifier.messageEnterMotion(key: Any? = null): Modifier {
    val reduce = rememberReduceMotion()
    var shown by remember(key) { mutableStateOf(reduce) }
    LaunchedEffect(key) { if (!reduce) shown = true }
    // 1.0.111 — iOS 감쇠 리듬: AppleEase 페이드 + appleSpring() 안착 (과하게 튀지 않는 무게감)
    val enterAlpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase),
        label = "msgEnterAlpha",
    )
    val lift by animateFloatAsState(
        targetValue = if (shown) 0f else LiquidGlassTokens.ENTER_LIFT.value,
        animationSpec = NexusMotion.appleSpring(),
        label = "msgEnterLift",
    )
    val sc by animateFloatAsState(
        targetValue = if (shown) 1f else LiquidGlassTokens.ENTER_SCALE_FROM,
        animationSpec = NexusMotion.appleSpring(),
        label = "msgEnterScale",
    )
    return graphicsLayer {
        alpha = enterAlpha
        translationY = lift.dp.toPx()
        scaleX = sc
        scaleY = sc
    }
}
