package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 1.0.75 — 3D·게임·물리 시뮬레이션 코딩 필수 규칙 (순수 로직).
 *
 * "마인크래프트 html로 만들어줘" 같은 요청에서 스폰 좌표가 지형 밖으로 떨어져 무한 낙하하고
 * 좁은 초록 네모 판만 그려지는 실패를 막기 위해, 코드 작성·수정 프롬프트에 자동으로 붙인다.
 */
object CodingRules {
    /** 1.0.75 — 프로젝트별로 보관하는 최대 교훈 개수 */
    const val MAX_LESSONS = 24

    /** 지형 높이맵을 먼저 만들고 스폰 y 를 바닥 높이 + 2 로 고정한다 */
    const val SPAWN_RULE =
        "지형 높이맵(heightmap)을 먼저 끝까지 생성하고, 플레이어 스폰 좌표는 반드시 y = groundHeight + 2 (스폰 x,z의 바닥 높이 + 2) 로 고정한다. 중력·낙하 전에 바닥 높이를 계산해 무한 낙하를 막는다."
    const val COLLISION_RULE =
        "플레이어·블록·지형은 AABB(축 정렬 경계 상자)로 충돌 검사하고, y <= groundHeight 이면 y = groundHeight, vy = 0 으로 바닥에 붙인다. 낙하 속도에는 상한을 둔다."
    const val LOOK_RULE =
        "조명(태양·환경광)·하늘(그라데이션·안개)·다양한 블록·재질(색·패턴·텍스처)로 장면을 풍성하게 그린다. 단색 초록 판 하나만 띄우지 않는다."
    const val CONTROL_RULE =
        "터치(가상 조이스틱·드래그 시점 회전·점프 버튼)와 키보드(WASD/화살표·Space·마우스 시점) 조작계를 둘 다 구현하고 화면에 조작 안내 HUD를 표시한다."
    const val LOOP_RULE =
        "requestAnimationFrame 루프에서 deltaTime(초)을 곱해 프레임 독립적으로 움직이고, 카메라가 플레이어를 따라간다. 캔버스는 창 크기·기기 픽셀비에 맞춰 resize하며, WebGL 컨텍스트가 없으면 2D Canvas 폴백을 둔다."

    val RULES_3D: List<String> = listOf(SPAWN_RULE, COLLISION_RULE, LOOK_RULE, CONTROL_RULE, LOOP_RULE)

    /** 3D 오픈월드·물리 시뮬레이션 계열 트리거 (2D 게임 전체에 억지로 지형·중력 규칙을 붙이지 않게 좁힌다) */
    private val triggers = listOf(
        "3d", "3디", "3차원", "마인크래프트", "오픈월드", "open world", "openworld", "시뮬레이션", "시뮬레이터",
        "물리 시뮬", "물리엔진", "물리 법칙", "중력", "옷", "옷감", "직물", "cloth", "physics", "복셀", "voxel",
        "샌드박스", "sandbox", "지형", "terrain", "fps", "레이싱", "rpg",
    )

    /** 3D·게임·물리 시뮬레이션 코딩 요청인지 */
    fun applies(goal: String, code: String = ""): Boolean {
        val g = goal.trim().lowercase()
        if (triggers.any { g.contains(it) }) return true
        val c = code.lowercase()
        val threeD = c.contains("webgl") || c.contains("three.") || c.contains("perspectivecamera") ||
            (c.contains("<canvas") && (c.contains("terrain") || c.contains("heightmap") || c.contains("gravity")))
        return threeD && (c.contains("ground") || c.contains("player"))
    }

    /** 프롬프트에 붙일 규칙 블록 (해당 없으면 "") */
    fun block(goal: String, code: String = ""): String {
        if (!applies(goal, code)) return ""
        return "# 3D·게임·물리 시뮬레이션 필수 규칙 (실패 방지 — 반드시 지켜라)\n" +
            RULES_3D.joinToString("\n") { "- $it" } +
            "\n- 바닥·높이 계산을 먼저 확인하지 않고 스폰 좌표를 (0,0,0) 같은 고정값으로 두지 마라. 화면에 단색 판만 보이면 실패다."
    }

    /** 코드에 지형 높이 계산·스폰 고정·바닥 충돌 처리가 있는지 (대소문자 무시) */
    fun hasGroundGuard(code: String): Boolean {
        val c = code.lowercase()
        val ground = listOf(
            "groundheight", "groundheightat", "heightat", "getheight", "terrainheight", "heightmap",
            "groundy", "floorheight", "surfaceheight", "groundlevel", "ground_height", "height_at",
            "raycast", "raycaster",
        ).any { c.contains(it) } || Regex("ground\\s*=\\s*null").containsMatchIn(c)
        val spawn = listOf("spawn", "player.y", "player.pos", "playerposition", "camera.position.y").any { c.contains(it) }
        val collide = listOf(
            "vy = 0", "vy=0", "vy = -0", "velocity.y = 0", "velocity.y=0", "velocity.y =0", "vy *= 0",
            "onground", "grounded", "aabb", "collision", "collide", "collider", "landed",
        ).any { c.contains(it) }
        return ground && spawn && collide
    }

    /** 터치·키보드 조작 입력 핸들러가 있는지 */
    fun hasControls(code: String): Boolean {
        val c = code.lowercase()
        val touch = c.contains("touchstart") || c.contains("pointerdown") || c.contains("pointermove") || c.contains("touchmove")
        val keys = c.contains("keydown") || c.contains("keyup")
        return touch && keys
    }
}

/** 실패에서 얻은 코딩 교훈 한 줄 */
data class CodingLesson(
    val text: String,
    val tag: String = "",
    val time: Long = 0L,
)

/**
 * 1.0.75 — 실행·시각 검증에서 실패한 원인을 짧은 교훈으로 누적해 다음 코딩 프롬프트에 자동 주입한다 (순수 로직).
 */
object ProjectMemory {
    const val MAX_CHARS = 220
    const val PROMPT_LESSONS = 12

    fun normalize(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(MAX_CHARS)

    /** 중복을 합치고 최근 [max]개만 남긴다 */
    fun add(
        list: List<CodingLesson>,
        lesson: String,
        tag: String = "",
        now: Long = 0L,
        max: Int = CodingRules.MAX_LESSONS,
    ): List<CodingLesson> {
        val t = normalize(lesson)
        if (t.length < 8) return list
        val key = t.lowercase()
        val without = list.filterNot { normalize(it.text).lowercase() == key }
        return (without + CodingLesson(t, tag.trim(), now)).takeLast(max.coerceAtLeast(1))
    }

    fun addAll(
        list: List<CodingLesson>,
        lessons: List<String>,
        tag: String = "",
        now: Long = 0L,
        max: Int = CodingRules.MAX_LESSONS,
    ): List<CodingLesson> = lessons.fold(list) { acc, l -> add(acc, l, tag, now, max) }

    /** 코딩 시스템 프롬프트에 붙일 과거 교훈 블록 (없으면 "") */
    fun promptBlock(list: List<CodingLesson>): String {
        if (list.isEmpty()) return ""
        return "# 과거 실행 검증에서 얻은 교훈 (같은 실패를 반복하지 마라)\n" +
            list.takeLast(PROMPT_LESSONS).joinToString("\n") { "- ${it.text}" }
    }

    /**
     * 실패한 실행 검증 결과(사유 + JS 오류)를 짧은 교훈으로 바꾼다.
     * 예) "마인크래프트 html: JS 오류 Uncaught ReferenceError: groundHeight is not defined"
     */
    fun lessonsFrom(goal: String, defects: List<String>, jsErrors: List<String> = emptyList()): List<String> {
        val tag = goal.trim().replace(Regex("\\s+"), " ").take(24).ifBlank { "코딩" }
        val out = LinkedHashSet<String>()
        jsErrors.take(3).forEach { e ->
            val brief = e.trim().replace(Regex("\\s+"), " ").take(110)
            if (brief.isNotEmpty()) out += "$tag: 실행하면 JS 오류가 난다 — $brief"
        }
        defects.filter { it.isNotBlank() }.take(4).forEach { d ->
            out += "$tag: 실행 검증 반려 사유 — ${d.trim().replace(Regex("\\s+"), " ").take(130)}"
        }
        return out.toList()
    }
}

/** 교훈 JSON 파일 저장소 (기기 filesDir/nexus_coding_lessons.json) */
class ProjectMemoryStore(private val file: File) {
    private var cache: List<CodingLesson>? = null

    private fun load(): List<CodingLesson> {
        cache?.let { return it }
        val loaded = runCatching {
            if (!file.exists()) emptyList() else {
                val arr = JSONArray(file.readText())
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val text = o.optString("text").trim()
                    if (text.isEmpty()) null else CodingLesson(text, o.optString("tag"), o.optLong("time"))
                }
            }
        }.getOrDefault(emptyList())
        cache = loaded
        return loaded
    }

    @Synchronized
    fun items(): List<CodingLesson> = load()

    @Synchronized
    fun add(lesson: String, tag: String = "", now: Long = System.currentTimeMillis()) {
        val next = ProjectMemory.add(load(), lesson, tag, now)
        if (next === load()) return
        cache = next
        save(next)
    }

    @Synchronized
    fun addAll(lessons: List<String>, tag: String = "", now: Long = System.currentTimeMillis()) {
        if (lessons.isEmpty()) return
        val next = ProjectMemory.addAll(load(), lessons, tag, now)
        cache = next
        save(next)
    }

    fun promptBlock(): String = ProjectMemory.promptBlock(items())

    @Synchronized
    fun clear() {
        cache = emptyList()
        runCatching { file.delete() }
    }

    private fun save(list: List<CodingLesson>) {
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            list.forEach { l -> arr.put(JSONObject().put("text", l.text).put("tag", l.tag).put("time", l.time)) }
            file.writeText(arr.toString())
        }
    }
}
