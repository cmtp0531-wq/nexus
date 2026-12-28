package com.nexus.agent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.nexus.agent.gaze.GazeCursorOverlay
import com.nexus.agent.hand.Hand3DModel
import com.nexus.agent.hand.Hand3DProjection
import com.nexus.agent.hand.HandJointSnapshot
import kotlinx.coroutines.delay
import kotlin.math.sin

/**
 * 1.0.92 — 설정 화면 실시간 3D 손 뼈대 미리보기.
 *  - [HandJointSnapshot] 의 worldLandmarks(3D · 미터)를 [Hand3DProjection] 원근 투영으로 그려 **진짜 3D 와이어프레임**으로 보여 준다.
 *  - 깊이(z)에 따라 선 굵기·명암·관절 구 크기가 달라진다 (가까운 관절은 굵고 밝게, 먼 관절은 얇고 흐리게).
 *  - 가려져 예측 보정된 관절(predictedJoints)은 **호박색 점선 + 하이라이트 링**으로 표시한다.
 *  - 왼손은 하늘색(L), 오른손은 분홍색(R) — 커서 커서 색과 같은 톤.
 *  - 손을 좌우로 드래그하면 시점을 돌릴 수 있고, 가만히 두면 미세하게 자동으로 좌우로 흔들려(`autoYaw ±14°`) 입체감을 준다.
 */
@Composable
fun Hand3DPreview(snap: HandJointSnapshot?, modifier: Modifier = Modifier) {
    var yawDeg by remember { mutableFloatStateOf(0f) }
    var pitchDeg by remember { mutableFloatStateOf(0f) }
    var tickMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            tickMs = System.currentTimeMillis()
            delay(33L)
        }
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(240.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    yawDeg += drag.x * 0.5f
                    pitchDeg = (pitchDeg + drag.y * 0.5f).coerceIn(-70f, 70f)
                }
            },
    ) {
        val joints = Hand3DModel.joints3D(snap)
        if (joints.isEmpty()) return@Canvas
        val autoYaw = sin(tickMs / 900.0).toFloat() * 14f
        val projected = Hand3DProjection.project(joints, size.width, size.height, yawDeg + autoYaw, pitchDeg)
        if (projected.isEmpty()) return@Canvas
        val isLeft = snap?.sideLabel == "왼손"
        val baseColor = Color(if (isLeft) GazeCursorOverlay.LEFT_COLOR else GazeCursorOverlay.RIGHT_COLOR)
        val predicted = snap?.predictedJoints.orEmpty()
        val minDepth = projected.minOf { it.depth }
        val maxDepth = projected.maxOf { it.depth }
        val span = (maxDepth - minDepth).coerceAtLeast(1e-4f)
        // 0 = 카메라에 가장 가까움, 1 = 가장 멂
        fun nearFactor(i: Int): Float = 1f - ((projected[i].depth - minDepth) / span).coerceIn(0f, 1f)

        // 뼈대 — 깊이에 따른 선 굵기·명암, 예측 보정된 관절로 이어지는 뼈는 점선 + 호박색
        for ((a, b) in Hand3DProjection.BONES) {
            val pa = projected[a]
            val pb = projected[b]
            val near = (nearFactor(a) + nearFactor(b)) * 0.5f
            val isPred = (a < predicted.size && predicted[a]) || (b < predicted.size && predicted[b])
            val alpha = (0.35f + 0.65f * near).coerceIn(0.2f, 1f)
            val width = (1.2f + 3.2f * near) * density
            val color = if (isPred) Color(0xFFFBBF24).copy(alpha = alpha) else baseColor.copy(alpha = alpha)
            val effect = if (isPred) PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) else null
            drawLine(color, Offset(pa.x, pa.y), Offset(pb.x, pb.y), strokeWidth = width, cap = StrokeCap.Round, pathEffect = effect)
        }
        // 관절 구 — 깊이에 따른 크기·명암, 가려져 예측 보정된 관절은 호박색 하이라이트
        projected.forEachIndexed { i, p ->
            val near = nearFactor(i)
            val isPred = i < predicted.size && predicted[i]
            val r = (2.2f + 3.8f * near) * density
            val alpha = (0.4f + 0.6f * near).coerceIn(0.25f, 1f)
            if (isPred) {
                drawCircle(Color(0xFFFBBF24).copy(alpha = 0.35f), radius = r + 4f * density, center = Offset(p.x, p.y))
                drawCircle(Color(0xFFFBBF24), radius = r, center = Offset(p.x, p.y))
            } else {
                drawCircle(baseColor.copy(alpha = alpha), radius = r, center = Offset(p.x, p.y))
                drawCircle(Color.White.copy(alpha = alpha * 0.8f), radius = r * 0.35f, center = Offset(p.x, p.y))
            }
        }
    }
}
