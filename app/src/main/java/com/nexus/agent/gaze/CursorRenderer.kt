package com.nexus.agent.gaze

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * 1.0.128 — 유리 커서 굴절용 화면 프레임 참조.
 * [bitmap] 은 화면 공유 스트림(ScreenCaptureStream)의 최신 저해상도 프레임(긴 변 ~480px)이고,
 * [screenWidth]×[screenHeight] 는 원본 화면 픽셀 크기다. 커서 주변 패치만 클립 안에서 살짝 굽혀 그린다.
 */
data class CursorLens(
    val bitmap: Bitmap,
    val frameWidth: Int,
    val frameHeight: Int,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    /**
     * 커서 화면 좌표([cx], [cy]) 주변 [radiusPx] 안의 평균 밝기(0~1).
     * 고대비(HIGH_CONTRAST) 재질이 밝은/어두운 배경을 스스로 판단해 반전할 때만 호출한다 (표본 5×5 · 비용 미미).
     */
    fun luminanceAround(cx: Float, cy: Float, radiusPx: Float): Float {
        val bmp = bitmap
        if (bmp.isRecycled || frameWidth <= 0 || frameHeight <= 0) return 0f
        val sx = frameWidth.toFloat() / screenWidth.coerceAtLeast(1)
        val sy = frameHeight.toFloat() / screenHeight.coerceAtLeast(1)
        val samples = IntArray(25)
        var n = 0
        for (gy in -2..2) {
            for (gx in -2..2) {
                val px = ((cx + gx * radiusPx * 0.5f) * sx).toInt().coerceIn(0, frameWidth - 1)
                val py = ((cy + gy * radiusPx * 0.5f) * sy).toInt().coerceIn(0, frameHeight - 1)
                samples[n++] = runCatching { bmp.getPixel(px, py) }.getOrDefault(0)
            }
        }
        return CursorGlide.averageLuminance(samples, n)
    }
}

/** 1.0.128 — 이번 프레임에 커서를 어떻게 그릴지 한 묶음으로 전달한다 (순수 데이터) */
data class CursorDrawSpec(
    val style: CursorStyle = CursorStyle(),
    val shape: CursorShape = CursorShape.ARROW,
    val badge: CursorBadge = CursorBadge.NONE,
    val stretch: Float = 0f,
    val leanDeg: Float = 0f,
    val pressSquash: Float = 0f,
    val timeMs: Long = 0L,
    val accentColor: Int = 0xFFFFFFFF.toInt(),
    /** 고대비 재질: true = 어두운 배경 → 밝은 커서 + 검은 테두리 */
    val highContrastInverted: Boolean = true,
    val lens: CursorLens? = null,
)

/**
 * 1.0.128 — `fr4gout/glide` 디자인 언어 커서 렌더러 (TapIndicatorOverlay · GazeCursorOverlay 공용).
 *
 *  · 모든 도형은 **dp 단위 · hotspot = (0,0)** 으로 만들고 캔버스를 `u = density × scale` 로 확대해 그린다.
 *    → 화살표 끝(0,0)이 정확히 클릭 좌표 (x, y) 를 가리킨다. 늘어남(stretch)도 (0,0) 기준이라 끝점이 절대 흔들리지 않는다.
 *  · 재질 5종: GLASS(이중 프레넬 림 · 스펙큘러 · 화면 패치 굴절) / METAL(브러시드 메탈) / INK(먹빛 + 얇은 흰 테두리) /
 *    CLAY(무광 클레이 · 사용자 색) / HIGH_CONTRAST(두꺼운 흑백 테두리 · 배경 밝기 자동 반전).
 *  · 모양 5종: ARROW(둥근 컴퓨터 화살표) / TEXT(I-빔) / HAND(손바닥·그랩) / ZOOM(돋보기) / LOADING(회전·호흡 링).
 *  · 블러 필터·그림자 0. 이모티콘 없음 — 배지·구슬은 전부 Canvas 벡터.
 */
class CursorRenderer(private val density: Float) {

    private val corner = CornerPathEffect(CursorGlide.ARROW_CORNER_RADIUS_DP)

    private val arrowPath = buildArrowDp()
    private val textPath = buildTextPath()
    private val handPath = buildHandPath()
    private val zoomPath = buildZoomPath()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val refractionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { style = Paint.Style.FILL }
    private val lensTintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val loadingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val badgeGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val beadFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val beadStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val beadHiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val innerCircle = Path()
    private val dstRect = RectF()
    private val loadingRect = RectF()

    // ─────────── 도형 경로 (dp · hotspot = (0,0)) ───────────

    private fun buildArrowDp(): Path {
        val p = Path()
        for (i in CursorGlide.ARROW_X.indices) {
            val x = CursorGlide.ARROW_X[i]
            val y = CursorGlide.ARROW_Y[i]
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }

    private fun buildTextPath(): Path {
        val stem = Path().apply { addRoundRect(-1.2f, -9.0f, 1.2f, 9.0f, 1.2f, 1.2f, Path.Direction.CW) }
        val top = Path().apply { addRoundRect(-4.2f, -9.8f, 4.2f, -7.5f, 1.1f, 1.1f, Path.Direction.CW) }
        val bottom = Path().apply { addRoundRect(-4.2f, 7.5f, 4.2f, 9.8f, 1.1f, 1.1f, Path.Direction.CW) }
        return unionOf(stem, top, bottom)
    }

    private fun buildHandPath(): Path {
        val palm = Path().apply { addRoundRect(-5.4f, -2.6f, 5.4f, 9.2f, 3.4f, 3.4f, Path.Direction.CW) }
        val index = Path().apply { addRoundRect(-5.2f, -8.4f, -2.7f, -1.2f, 1.25f, 1.25f, Path.Direction.CW) }
        val middle = Path().apply { addRoundRect(-2.5f, -10.4f, 0.0f, -1.2f, 1.25f, 1.25f, Path.Direction.CW) }
        val ring = Path().apply { addRoundRect(0.3f, -9.8f, 2.8f, -1.2f, 1.25f, 1.25f, Path.Direction.CW) }
        val pinky = Path().apply { addRoundRect(3.1f, -7.6f, 5.4f, -1.0f, 1.15f, 1.15f, Path.Direction.CW) }
        val thumb = Path().apply {
            addRoundRect(-8.4f, -0.6f, -5.8f, 4.6f, 1.3f, 1.3f, Path.Direction.CW)
            transform(Matrix().apply { setRotate(-28f, -5.4f, 2.6f) })
        }
        return unionOf(palm, index, middle, ring, pinky, thumb)
    }

    private fun buildZoomPath(): Path {
        val outer = Path().apply { addCircle(0f, 0f, 6.2f, Path.Direction.CW) }
        val inner = Path().apply { addCircle(0f, 0f, 4.4f, Path.Direction.CW) }
        outer.op(inner, Path.Op.DIFFERENCE)
        val handle = Path().apply {
            addRoundRect(-1.15f, 4.8f, 1.15f, 9.2f, 1.15f, 1.15f, Path.Direction.CW)
            transform(Matrix().apply { setRotate(45f) })
        }
        return unionOf(outer, handle)
    }

    private fun unionOf(vararg parts: Path): Path {
        var acc = parts[0]
        for (i in 1 until parts.size) {
            val tmp = Path()
            tmp.op(acc, parts[i], Path.Op.UNION)
            acc = tmp
        }
        return acc
    }

    private fun shapePath(shape: CursorShape): Path = when (shape) {
        CursorShape.ARROW -> arrowPath
        CursorShape.TEXT -> textPath
        CursorShape.HAND -> handPath
        CursorShape.ZOOM -> zoomPath
        CursorShape.LOADING -> arrowPath
    }

    private fun boundsOf(shape: CursorShape): RectF = when (shape) {
        CursorShape.ARROW -> RectF(-0.6f, -0.6f, 12.3f, 19.6f)
        CursorShape.TEXT -> RectF(-4.6f, -10.2f, 4.6f, 10.2f)
        CursorShape.HAND -> RectF(-9.8f, -10.8f, 6.4f, 10.2f)
        CursorShape.ZOOM -> RectF(-7.6f, -7.6f, 8.6f, 8.6f)
        CursorShape.LOADING -> RectF(-8f, -8f, 8f, 8f)
    }

    // ─────────── 메인 ───────────

    /**
     * 커서를 그린다. [cx], [cy] 는 화면 px 좌표이며 **정확한 클릭 지점(hotspot)** 이다.
     * 도착 후에는 [CursorDrawSpec.stretch] = 0 이라 모양이 속성 그대로 (x, y) 에 꽂혀 있다.
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, spec: CursorDrawSpec) {
        val style = spec.style
        val scale = CursorGlide.clampScale(style.scale)
        val u = density * scale
        if (u <= 0f) return
        val shape = spec.shape
        val stretch = if (style.noDelay) 0f else spec.stretch.coerceAtLeast(0f)
        val press = spec.pressSquash.coerceAtLeast(0f)
        val sx = CursorGlide.stretchScaleX(stretch) * (1f - press)
        val sy = CursorGlide.stretchScaleY(stretch) * (1f + press * 0.5f)
        canvas.save()
        canvas.translate(cx, cy)
        if (stretch > 0.001f && spec.leanDeg != 0f) canvas.rotate(spec.leanDeg)
        canvas.scale(u * sx, u * sy)
        if (shape == CursorShape.LOADING) {
            drawLoading(canvas, spec)
        } else {
            val path = shapePath(shape)
            val b = boundsOf(shape)
            when (style.material) {
                CursorMaterial.GLASS -> drawGlass(canvas, path, b, spec, cx, cy, u)
                CursorMaterial.METAL -> drawMetal(canvas, path, b, spec)
                CursorMaterial.INK -> drawInk(canvas, path, b)
                CursorMaterial.CLAY -> drawClay(canvas, path, b, spec)
                CursorMaterial.HIGH_CONTRAST -> drawHighContrast(canvas, path, spec)
            }
            if (spec.badge != CursorBadge.NONE) drawBadge(canvas, shape, spec)
        }
        canvas.restore()
    }

    // ─────────── 재질: 유리(GLASS) ───────────

    private fun drawGlass(canvas: Canvas, path: Path, b: RectF, spec: CursorDrawSpec, cx: Float, cy: Float, u: Float) {
        val w = b.width()
        val h = b.height()
        // 맑은 저불투명 유리 채움 (블러 0)
        fillPaint.pathEffect = corner
        fillPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.5f, b.bottom,
            intArrayOf(0x4DFFFFFF, 0x24FFFFFF, 0x0EFFFFFF),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        // ① 진짜 굴절 — 화면 공유 프레임이 살아 있을 때만. 없으면 아래 프레넬 폴백만으로 가볍게 그린다 (렉 0)
        if (spec.lens != null) drawGlassRefraction(canvas, path, b, spec, cx, cy, u)

        // ② 내부 굴절 명암·광택 (모양 안쪽에만)
        canvas.save()
        canvas.clipPath(path)
        refractionPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.6f, b.top + h * 0.78f,
            intArrayOf(0x40FFFFFF, 0x00FFFFFF, 0x1A000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(b, refractionPaint)
        sheenPaint.shader = RadialGradient(
            b.left + w * 0.26f, b.top + h * 0.2f, maxOf(w, h) * 0.62f,
            intArrayOf(0x66FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(b, sheenPaint)
        canvas.restore()

        // ③ 이중 프레넬 굴절 림 — 바깥 하이라이트 림
        rimPaint.pathEffect = corner
        rimPaint.strokeWidth = 1.4f
        rimPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.35f, b.bottom,
            intArrayOf(0xE6FFFFFF.toInt(), 0x59FFFFFF, 0x99FFFFFF.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, rimPaint)

        // ④ 안쪽 꺾인 내측 반사선 (중심으로 0.78 배 축소한 같은 모양)
        val ccx = CursorGlide.shapeCenterX(spec.shape)
        val ccy = CursorGlide.shapeCenterY(spec.shape)
        canvas.save()
        canvas.scale(0.78f, 0.78f, ccx, ccy)
        innerRimPaint.shader = null
        innerRimPaint.color = 0x66FFFFFF
        canvas.drawPath(path, innerRimPaint)
        canvas.restore()

        // ⑤ 대각선 프리즘 스펙큘러 (좌상단 밝음 → 투명 → 우하단 옅게)
        specPaint.pathEffect = corner
        specPaint.strokeWidth = 1.3f
        specPaint.shader = LinearGradient(
            b.left, b.top, b.left + w, b.top + h,
            intArrayOf(0xB3FFFFFF.toInt(), 0x00FFFFFF, 0x40FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, specPaint)
        specPaint.shader = null
    }

    /**
     * 1.0.128 — 실제 화면 패치 굴절: 최신 저해상도 프레임을 모양 안쪽에 클립해 그리고,
     * 중심 원 바깥(가장자리)은 `1 + LENS_STRENGTH` 배 확대한 패치를 한 겹 더 그려 유리가 배경을 굽혀 보이게 한다.
     * 굽힘 계수는 [CursorGlide.refract] 와 같은 볼록 렌즈 모델이다.
     */
    private fun drawGlassRefraction(canvas: Canvas, path: Path, b: RectF, spec: CursorDrawSpec, cx: Float, cy: Float, u: Float) {
        val lens = spec.lens ?: return
        val bmp = lens.bitmap
        if (bmp.isRecycled || lens.screenWidth <= 0 || lens.screenHeight <= 0) return
        val sw = lens.screenWidth.toFloat()
        val sh = lens.screenHeight.toFloat()
        // 현재 캔버스는 (cx, cy) 이동 + u 배율 — 화면 px 원점에 대응하는 dp 좌표로 비트맵 전체를 그린다
        dstRect.set(-cx / u, -cy / u, (sw - cx) / u, (sh - cy) / u)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawBitmap(bmp, null, dstRect, lensPaint)
        val ccx = b.centerX()
        val ccy = b.centerY()
        innerCircle.reset()
        innerCircle.addCircle(ccx, ccy, minOf(b.width(), b.height()) * 0.30f, Path.Direction.CW)
        canvas.save()
        canvas.clipOutPath(innerCircle)
        val k = 1f + CursorGlide.LENS_STRENGTH
        canvas.scale(k, k, ccx, ccy)
        canvas.drawBitmap(bmp, null, dstRect, lensPaint)
        canvas.restore()
        lensTintPaint.color = 0x22FFFFFF
        canvas.drawPath(path, lensTintPaint)
        canvas.restore()
    }

    // ─────────── 재질: 메탈(METAL) ───────────

    private fun drawMetal(canvas: Canvas, path: Path, b: RectF, spec: CursorDrawSpec) {
        val w = b.width()
        val h = b.height()
        fillPaint.pathEffect = corner
        fillPaint.shader = LinearGradient(
            b.left, b.top, b.left + w, b.top + h,
            intArrayOf(0xFFF4F6F8.toInt(), 0xFFB9C0C8.toInt(), 0xFFE8EBEF.toInt(), 0xFF868D96.toInt(), 0xFFD3D8DD.toInt()),
            floatArrayOf(0f, 0.26f, 0.5f, 0.78f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        // 브러시드 메탈 결 (모양 안쪽에만 가는 사선)
        canvas.save()
        canvas.clipPath(path)
        linePaint.strokeWidth = 0.5f
        linePaint.color = 0x1AFFFFFF
        for (f in floatArrayOf(0.24f, 0.42f, 0.62f, 0.8f)) {
            canvas.drawLine(b.left, b.top + h * f, b.right, b.top + h * f - w * 0.08f, linePaint)
        }
        linePaint.color = 0x14000000
        for (f in floatArrayOf(0.31f, 0.52f, 0.71f)) {
            canvas.drawLine(b.left, b.top + h * f, b.right, b.top + h * f - w * 0.08f, linePaint)
        }
        canvas.restore()

        // 선명한 메탈 림
        rimPaint.pathEffect = corner
        rimPaint.strokeWidth = 1.3f
        rimPaint.shader = null
        rimPaint.color = 0xFF3B4046.toInt()
        canvas.drawPath(path, rimPaint)

        // 밝은 상단 스펙큘러
        specPaint.pathEffect = corner
        specPaint.strokeWidth = 1.1f
        specPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.7f, b.top + h * 0.75f,
            intArrayOf(0xE6FFFFFF.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, specPaint)
        specPaint.shader = null

        // 안쪽 반사선
        val ccx = CursorGlide.shapeCenterX(spec.shape)
        val ccy = CursorGlide.shapeCenterY(spec.shape)
        canvas.save()
        canvas.scale(0.78f, 0.78f, ccx, ccy)
        innerRimPaint.shader = null
        innerRimPaint.color = 0x4DFFFFFF
        canvas.drawPath(path, innerRimPaint)
        canvas.restore()
    }

    // ─────────── 재질: 잉크(INK) ───────────

    private fun drawInk(canvas: Canvas, path: Path, b: RectF) {
        val w = b.width()
        val h = b.height()
        fillPaint.pathEffect = corner
        fillPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.4f, b.bottom,
            intArrayOf(0xF2121216.toInt(), 0xF208080B.toInt()),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        // 먹빛 위 옅은 광택
        canvas.save()
        canvas.clipPath(path)
        sheenPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.3f, b.top + h * 0.45f,
            intArrayOf(0x33FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(b, sheenPaint)
        canvas.restore()

        // 얇은 흰 테두리
        rimPaint.pathEffect = corner
        rimPaint.strokeWidth = 1.3f
        rimPaint.shader = null
        rimPaint.color = 0xFFF2F2F2.toInt()
        canvas.drawPath(path, rimPaint)

        innerRimPaint.shader = null
        innerRimPaint.color = 0x40FFFFFF
        canvas.save()
        canvas.scale(0.82f, 0.82f, b.centerX(), b.centerY())
        canvas.drawPath(path, innerRimPaint)
        canvas.restore()
    }

    // ─────────── 재질: 클레이(CLAY) ───────────

    private fun drawClay(canvas: Canvas, path: Path, b: RectF, spec: CursorDrawSpec) {
        val w = b.width()
        val h = b.height()
        val base = spec.style.clayColor
        val light = blend(base, 0xFFFFFFFF.toInt(), 0.32f)
        val dark = blend(base, 0xFF000000.toInt(), 0.22f)
        // 부드러운 무광 클레이 — 위 왼쪽 밝고 아래 오른쪽 어둡게
        fillPaint.pathEffect = corner
        fillPaint.shader = LinearGradient(
            b.left, b.top, b.left + w * 0.75f, b.top + h,
            intArrayOf(light, base, dark),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, fillPaint)

        // 무광 — 광택 대신 아주 부드러운 상단 확산 하이라이트
        canvas.save()
        canvas.clipPath(path)
        sheenPaint.shader = RadialGradient(
            b.left + w * 0.3f, b.top + h * 0.22f, maxOf(w, h) * 0.55f,
            intArrayOf(withAlpha(light, 0x66), 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(b, sheenPaint)
        canvas.restore()

        // 낮은 대비의 부드러운 클레이 림
        rimPaint.pathEffect = corner
        rimPaint.strokeWidth = 1.5f
        rimPaint.shader = null
        rimPaint.color = withAlpha(blend(base, 0xFF000000.toInt(), 0.45f), 0xB8)
        canvas.drawPath(path, rimPaint)
    }

    // ─────────── 재질: 고대비(HIGH_CONTRAST) ───────────

    private fun drawHighContrast(canvas: Canvas, path: Path, spec: CursorDrawSpec) {
        val light = spec.highContrastInverted
        fillPaint.pathEffect = corner
        fillPaint.shader = null
        fillPaint.color = if (light) 0xFFFBFBFB.toInt() else 0xFF0A0A0C.toInt()
        canvas.drawPath(path, fillPaint)
        rimPaint.pathEffect = corner
        rimPaint.strokeWidth = 2.4f
        rimPaint.shader = null
        rimPaint.color = if (light) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawPath(path, rimPaint)
    }

    // ─────────── 모양: 대기 링(LOADING) ───────────

    private fun drawLoading(canvas: Canvas, spec: CursorDrawSpec) {
        val angle = CursorGlide.loadingAngle(spec.timeMs)
        val alpha = CursorGlide.loadingAlpha(spec.timeMs)
        val colors: Pair<Int, Int> = when (spec.style.material) {
            CursorMaterial.GLASS -> 0xFFFFFFFF.toInt() to 0xFFE9F2FF.toInt()
            CursorMaterial.METAL -> 0xFFE8EBEF.toInt() to 0xFF9AA2AC.toInt()
            CursorMaterial.INK -> 0xFFF5F5F5.toInt() to 0xFFF5F5F5.toInt()
            CursorMaterial.CLAY -> spec.style.clayColor to blend(spec.style.clayColor, 0xFF000000.toInt(), 0.35f)
            CursorMaterial.HIGH_CONTRAST -> {
                val c = if (spec.highContrastInverted) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
                c to c
            }
        }
        val stroke = colors.first
        val dot = colors.second
        val a = (alpha * 255f).toInt().coerceIn(20, 255)
        loadingPaint.style = Paint.Style.STROKE
        loadingPaint.strokeWidth = 2.4f
        loadingPaint.strokeCap = Paint.Cap.ROUND
        loadingPaint.color = withAlpha(stroke, a)
        loadingRect.set(-7f, -7f, 7f, 7f)
        canvas.drawArc(loadingRect, angle, 250f, false, loadingPaint)
        loadingPaint.style = Paint.Style.FILL
        loadingPaint.color = withAlpha(dot, (a * 0.9f).toInt().coerceIn(20, 255))
        canvas.drawCircle(0f, 0f, 1.6f, loadingPaint)
    }

    // ─────────── 작은 상태 배지 · 스크롤 구슬 ───────────

    private fun drawBadge(canvas: Canvas, shape: CursorShape, spec: CursorDrawSpec) {
        val badge = spec.badge
        if (badge == CursorBadge.NONE) return
        val pos: Pair<Float, Float> = when (shape) {
            CursorShape.ARROW -> 11.5f to 15.0f
            CursorShape.TEXT -> 6.2f to 6.2f
            CursorShape.HAND -> 6.4f to 8.6f
            CursorShape.ZOOM -> 7.6f to 7.2f
            CursorShape.LOADING -> 7.4f to 7.4f
        }
        val bx = pos.first
        val by = pos.second
        val material = spec.style.material
        val tone: Triple<Int, Int, Int> = when (material) {
            CursorMaterial.GLASS -> Triple(0xE6151518.toInt(), 0xFFFFFFFF.toInt(), 0xCCFFFFFF.toInt())
            CursorMaterial.METAL -> Triple(0xF230343A.toInt(), 0xFFFFFFFF.toInt(), 0xAAFFFFFF.toInt())
            CursorMaterial.INK -> Triple(0xF2F5F5F5.toInt(), 0xFF101013.toInt(), 0x66000000)
            CursorMaterial.CLAY -> Triple(
                withAlpha(blend(spec.style.clayColor, 0xFF000000.toInt(), 0.55f), 0xF0),
                0xFFFFFFFF.toInt(),
                0x66FFFFFF,
            )
            CursorMaterial.HIGH_CONTRAST -> if (spec.highContrastInverted) {
                Triple(0xFFFBFBFB.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt())
            } else {
                Triple(0xFF0A0A0C.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())
            }
        }
        val bg = tone.first
        val fg = tone.second
        val stroke = tone.third
        val r = 5.0f
        badgeFillPaint.color = bg
        canvas.drawCircle(bx, by, r, badgeFillPaint)
        badgeStrokePaint.color = stroke
        badgeStrokePaint.strokeWidth = if (material == CursorMaterial.HIGH_CONTRAST) 1.4f else 0.9f
        canvas.drawCircle(bx, by, r, badgeStrokePaint)
        badgeGlyphPaint.color = fg
        badgeGlyphPaint.strokeWidth = 1.1f
        when (badge) {
            CursorBadge.TEXT_INPUT -> {
                // I-빔: 세로 기둥 + 위아래 가로선
                badgeGlyphPaint.style = Paint.Style.STROKE
                canvas.drawLine(bx, by - 2.7f, bx, by + 2.7f, badgeGlyphPaint)
                canvas.drawLine(bx - 1.8f, by - 2.1f, bx + 1.8f, by - 2.1f, badgeGlyphPaint)
                canvas.drawLine(bx - 1.8f, by + 2.1f, bx + 1.8f, by + 2.1f, badgeGlyphPaint)
            }
            CursorBadge.PASTE -> {
                // 복사/붙여넣기: 겹쳐진 종이 두 장
                badgeGlyphPaint.style = Paint.Style.STROKE
                canvas.drawRoundRect(bx - 2.8f, by - 1.6f, bx + 1.2f, by + 2.8f, 0.8f, 0.8f, badgeGlyphPaint)
                canvas.drawRoundRect(bx - 1.2f, by - 2.8f, bx + 2.8f, by + 1.6f, 0.8f, 0.8f, badgeGlyphPaint)
            }
            CursorBadge.SCROLL_UP, CursorBadge.SCROLL_DOWN -> {
                // 스크롤 방향 셰브론
                badgeGlyphPaint.style = Paint.Style.STROKE
                val dir = if (badge == CursorBadge.SCROLL_UP) -1f else 1f
                val tipY = by + dir * 1.8f
                val backY = by - dir * 1.6f
                canvas.drawLine(bx, backY, bx, tipY, badgeGlyphPaint)
                canvas.drawLine(bx - 1.9f, tipY - dir * 1.7f, bx, tipY, badgeGlyphPaint)
                canvas.drawLine(bx + 1.9f, tipY - dir * 1.7f, bx, tipY, badgeGlyphPaint)
            }
            CursorBadge.NONE -> {}
        }

        // 스크롤 구슬 — 손 옆을 작은 물방울이 굴러간다 (스크롤 방향으로)
        if (badge == CursorBadge.SCROLL_UP || badge == CursorBadge.SCROLL_DOWN) {
            val prog = CursorGlide.scrollBeadProgress(spec.timeMs)
            val dir = if (badge == CursorBadge.SCROLL_DOWN) 1f else -1f
            val beadY = CursorGlide.scrollBeadOffsetDp(prog) * dir
            val beadX = bx + 6.4f
            beadFillPaint.color = bg
            canvas.drawCircle(beadX, beadY, 2.4f, beadFillPaint)
            beadStrokePaint.color = stroke
            beadStrokePaint.strokeWidth = 0.8f
            canvas.drawCircle(beadX, beadY, 2.4f, beadStrokePaint)
            beadHiPaint.color = 0xCCFFFFFF.toInt()
            canvas.drawCircle(beadX - 0.7f, beadY - 0.8f, 0.7f, beadHiPaint)
        }
    }

    // ─────────── 색 유틸 ───────────

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun blend(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val ar = (a shr 16) and 0xFF
        val ag = (a shr 8) and 0xFF
        val ab = a and 0xFF
        val br = (b shr 16) and 0xFF
        val bg = (b shr 8) and 0xFF
        val bb = b and 0xFF
        val r = (ar + (br - ar) * k).toInt().coerceIn(0, 255)
        val g = (ag + (bg - ag) * k).toInt().coerceIn(0, 255)
        val bl = (ab + (bb - ab) * k).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }
}
