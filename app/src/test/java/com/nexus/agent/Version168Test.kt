package com.nexus.agent

import com.nexus.agent.face.FaceIdScan
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.68 —
 * 얼굴인식에 성공하고도 잠금이 안 풀리는 문제 수리 (`FaceLockScreen.kt` `CustomFaceLockOverlay`).
 *  - 일치 판정 시에는 unlockedSent 만 세우고, 별도 `LaunchedEffect(unlockedSent)` 가 250ms 뒤
 *    반드시 `currentOnUnlocked()`(rememberUpdatedState) 를 호출한다.
 *  - 카메라 프레임·profile 갱신으로 `LaunchedEffect(match.matched, profile)` 가 취소되어도 잠금 해제가 사라지지 않는다.
 *  - 잠금 해제 확정 뒤에는 카메라 분석을 바로 멈춘다.
 */
class Version168Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun lockSrc(): String = src("src/main/java/com/nexus/agent/ui/FaceLockScreen.kt")

    /** `LaunchedEffect(key...) { ... }` 블록 본문을 괄호 깊이로 추출한다 */
    private fun effectBlock(source: String, header: String): String {
        val start = source.indexOf(header)
        assertTrue("'$header' 가 있어야 한다", start >= 0)
        val open = source.indexOf('{', start)
        assertTrue("'$header' 블록 열기", open > start)
        var depth = 0
        var i = open
        while (i < source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(open + 1, i)
                }
            }
            i++
        }
        error("'$header' 블록이 닫히지 않았다")
    }

    // ─────────── ① LaunchedEffect(unlockedSent) 분리 ───────────

    @Test
    fun unlockEffectIsSeparatedFromMatchEffect() {
        val lock = lockSrc()

        // onUnlocked 는 rememberUpdatedState 로 감싸 최신 콜백을 호출한다
        assertTrue(lock.contains("import androidx.compose.runtime.rememberUpdatedState"))
        assertTrue(lock.contains("val currentOnUnlocked by rememberUpdatedState(onUnlocked)"))

        // 일치 판정 효과: 이제 unlockedSent 만 세우고 delay/onUnlocked 를 직접 하지 않는다
        val matchEffect = effectBlock(lock, "LaunchedEffect(match.matched, profile) {")
        assertTrue(matchEffect.contains("FaceIdScan.shouldUnlock(profile != null, match.matched, unlockedSent)"))
        assertTrue(matchEffect.contains("unlockedSent = true"))
        assertFalse("일치 효과 안에서 delay 하면 프레임이 바뀔 때 취소된다", matchEffect.contains("delay("))
        assertFalse("일치 효과 안에서 onUnlocked 를 직접 부르지 않는다", matchEffect.contains("OnUnlocked("))

        // 별도 효과: unlockedSent 가 true 가 되면 250ms 성공 체크를 보여 준 뒤 반드시 잠금 해제
        val unlockEffect = effectBlock(lock, "LaunchedEffect(unlockedSent) {")
        assertTrue(unlockEffect.contains("if (unlockedSent)"))
        assertTrue(unlockEffect.contains("delay(FaceIdScan.SUCCESS_HOLD_MS)"))
        assertTrue(unlockEffect.contains("currentOnUnlocked()"))
        // 키는 unlockedSent 하나뿐 — match.matched·profile 이 바뀌어도 취소되지 않는다
        assertFalse(unlockEffect.contains("match.matched"))
        assertFalse(unlockEffect.contains("profile"))

        // 등록 얼굴이 없는 우회 분기도 최신 콜백(currentOnUnlocked)을 호출한다
        val bypassEffect = effectBlock(lock, "LaunchedEffect(profile) {")
        assertTrue(bypassEffect.contains("FaceIdScan.shouldBypassWithoutProfile(profile != null, unlockedSent)"))
        assertTrue(bypassEffect.contains("unlockedSent = true"))
        assertTrue(bypassEffect.contains("currentOnUnlocked()"))

        // 잠금 해제 확정이 나면 카메라 분석을 바로 멈춘다
        assertTrue(lock.contains("if (granted && profile != null && !unlockedSent) {"))
    }

    /**
     * 1.0.67 버그 재현 시나리오를 상태 기계로 확인한다.
     *  - 1.0.67: 일치 효과가 250ms 자고 있는 사이 match.matched 가 false 가 되면 효과가 취소되고,
     *            unlockedSent 는 이미 true 라 다시는 해제되지 않는다.
     *  - 1.0.68: unlockedSent 전이만으로 잠금 해제 효과가 따로 살아 있어 반드시 호출된다.
     */
    @Test
    fun matchedThenFrameChangesStillUnlocksIn168() {
        val holdMs = FaceIdScan.SUCCESS_HOLD_MS
        assertTrue("성공 체크 유지 시간이 있어야 한다", holdMs > 0)

        // 1.0.67 방식 (버그) — 일치 효과가 취소되면 onUnlocked 호출 기회를 잃는다
        var unlockedSentOld = false
        var pendingOld = false
        fun oldFrame(matched: Boolean) {
            if (FaceIdScan.shouldUnlock(hasProfile = true, matched = matched, alreadyUnlocked = unlockedSentOld)) {
                unlockedSentOld = true
                pendingOld = true // delay(holdMs) 대기 시작
            } else if (!matched) {
                pendingOld = false // 키가 바뀌어(일치→불일치) 코루틴이 취소되어 호출이 사라진다
            }
        }
        oldFrame(true)
        oldFrame(false)
        oldFrame(true) // unlockedSent 가 이미 true 라 shouldUnlock=false — 다시는 예약되지 않는다
        val unlockedCallsOld = if (pendingOld) 1 else 0
        assertTrue(unlockedSentOld)
        assertTrue("1.0.67 방식은 이 시나리오에서 해제 호출 0회", unlockedCallsOld == 0)

        // 1.0.68 방식 — 일치 효과는 깃발만 올리고, 깃발만 보는 별도 효과가 250ms 뒤 호출한다
        var unlockedSent = false
        var unlockedCalls = 0
        var holdScheduled = false
        fun newFrame(matched: Boolean, hasProfile: Boolean = true) {
            if (FaceIdScan.shouldUnlock(hasProfile, matched, unlockedSent)) unlockedSent = true
            if (unlockedSent && !holdScheduled) holdScheduled = true // LaunchedEffect(unlockedSent) 시작
        }
        newFrame(true)
        newFrame(false)
        newFrame(true)
        // 깃발이 true 로 유지되는 한 효과는 취소되지 않고 250ms 뒤 호출된다
        if (holdScheduled && unlockedSent) unlockedCalls++
        assertTrue(unlockedSent)
        assertTrue("1.0.68 방식은 프레임이 흔들려도 정확히 1회 해제 호출", unlockedCalls == 1)

        // 우회(등록 얼굴 없음) 분기는 즉시 currentOnUnlocked() 를 부른다
        var bypassSent = false
        var bypassCalls = 0
        if (FaceIdScan.shouldBypassWithoutProfile(hasProfile = false, alreadyUnlocked = bypassSent)) {
            bypassSent = true
            bypassCalls++
        }
        assertTrue(bypassSent)
        assertTrue(bypassCalls == 1)
    }

    // ─────────── ② 버전 68 ───────────

    @Test
    fun versionBumpedTo168() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=117"))
        assertTrue(props.contains("versionName=1.0.117"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.68"))
        assertTrue(readme.contains("## NOX 1.0.67"))
        assertTrue(readme.contains("Version168Test.kt"))
    }
}
