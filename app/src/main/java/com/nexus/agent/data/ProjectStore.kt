package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 1.0.23 — Claude Projects 스타일 프로젝트 폴더.
 * 이름 · 지시사항(시스템 프롬프트) · 참고 자료 파일 목록을 가진다.
 * 프로젝트 안에서 새 대화를 시작하면 지시사항과 참고 자료가 대화 맥락에 자동으로 들어간다.
 */
data class Project(
    val id: Long,
    val name: String,
    val instructions: String = "",
    val files: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject {
        val arr = JSONArray(); files.forEach { arr.put(it) }
        return JSONObject().put("id", id).put("name", name).put("instructions", instructions)
            .put("files", arr).put("createdAt", createdAt).put("updatedAt", updatedAt)
    }

    companion object {
        const val MAX_NAME = 40
        const val MAX_INSTRUCTIONS = 4000
        fun fromJson(o: JSONObject): Project? {
            val id = o.optLong("id")
            if (id == 0L) return null
            val f = o.optJSONArray("files")
            val files = if (f == null) emptyList() else (0 until f.length()).mapNotNull { f.optString(it).takeIf { s -> s.isNotBlank() } }
            return Project(
                id = id,
                name = o.optString("name").trim().take(MAX_NAME).ifBlank { "프로젝트" },
                instructions = o.optString("instructions").take(MAX_INSTRUCTIONS),
                files = files,
                createdAt = o.optLong("createdAt"),
                updatedAt = o.optLong("updatedAt"),
            )
        }
    }
}

object ProjectCodec {
    fun encode(list: List<Project>): String {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun decode(json: String): List<Project> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { Project.fromJson(it) } }
            .sortedByDescending { it.updatedAt }
    } catch (e: Exception) {
        emptyList()
    }
}

/** 프로젝트 지시사항·참고 자료를 대화 프롬프트에 넣는 순수 로직 */
object ProjectContext {
    /** 텍스트로 읽을 수 있는 파일 확장자 (나머지는 이름·크기만 알려 준다) */
    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "csv", "json", "xml", "html", "htm", "css", "js", "kt", "java", "py", "ts", "tsx",
        "yaml", "yml", "log", "srt", "rtf",
    )

    fun isTextFile(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in TEXT_EXTS

    /** 참고 자료 목록을 프롬프트용 문자열로 자른다. 텍스트 파일은 내용을, 나머지는 이름과 크기만 적는다. */
    fun clipFiles(files: List<Pair<String, String>>, perFile: Int = 3000, total: Int = 9000): String {
        if (files.isEmpty()) return ""
        val sb = StringBuilder()
        var left = total
        files.forEach { (name, text) ->
            if (left <= 0) return@forEach
            val body = text.trim()
            val take = minOf(perFile, left)
            sb.append("### ").append(name).append('\n')
            if (body.isEmpty()) sb.append("(내용 없음 또는 읽을 수 없는 형식)\n")
            else {
                sb.append(body.take(take))
                if (body.length > take) sb.append("\n…(이하 생략)")
                sb.append('\n')
                left -= minOf(body.length, take)
            }
            sb.append('\n')
        }
        return sb.toString().trim()
    }

    /** 대화 시스템 프롬프트 끝에 붙는 프로젝트 블록. 프로젝트 정보가 없으면 빈 문자열. */
    fun promptBlock(projectName: String, instructions: String, referenceFiles: String = ""): String {
        val n = projectName.trim()
        val ins = instructions.trim()
        if (n.isEmpty() && ins.isEmpty() && referenceFiles.isBlank()) return ""
        val sb = StringBuilder("# 프로젝트")
        if (n.isNotEmpty()) sb.append(" · ").append(n)
        sb.append('\n')
        if (ins.isNotEmpty()) {
            sb.append("- 이 대화는 '$n' 프로젝트 안에서 진행된다. 아래 프로젝트 지시사항을 항상 따른다.\n")
            sb.append("## 프로젝트 지시사항\n").append(ins).append('\n')
        }
        if (referenceFiles.isNotBlank()) {
            sb.append("\n## 프로젝트 참고 자료\n").append(referenceFiles.trim()).append('\n')
        }
        sb.append("- 프로젝트 규칙은 답변 내용·형식에 적용하되, 사용자의 현재 요청이 우선한다.")
        return sb.toString()
    }
}

class ProjectStore(context: Context) {
    private val root = File(context.filesDir, "nexus_projects").apply { runCatching { mkdirs() } }
    private val file = File(context.filesDir, "projects.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Project>> = _items

    private fun load(): List<Project> = runCatching {
        if (!file.exists()) emptyList() else ProjectCodec.decode(file.readText())
    }.getOrDefault(emptyList())

    private fun save() { runCatching { file.writeText(ProjectCodec.encode(_items.value)) } }

    private fun nextId(): Long = maxOf(System.currentTimeMillis(), (_items.value.maxOfOrNull { it.id } ?: 0L) + 1)

    fun dirOf(id: Long): File = File(root, id.toString()).apply { runCatching { mkdirs() } }

    fun fileOf(project: Project, name: String): File = File(dirOf(project.id), name)

    @Synchronized
    fun create(name: String, instructions: String = ""): Project {
        val now = System.currentTimeMillis()
        val p = Project(
            id = nextId(),
            name = name.trim().take(Project.MAX_NAME).ifBlank { "새 프로젝트" },
            instructions = instructions.take(Project.MAX_INSTRUCTIONS),
            createdAt = now, updatedAt = now,
        )
        _items.value = (listOf(p) + _items.value).sortedByDescending { it.updatedAt }
        save()
        return p
    }

    @Synchronized
    fun update(p: Project) {
        val clean = p.copy(
            name = p.name.trim().take(Project.MAX_NAME).ifBlank { "프로젝트" },
            instructions = p.instructions.take(Project.MAX_INSTRUCTIONS),
            updatedAt = System.currentTimeMillis(),
        )
        _items.value = _items.value.map { if (it.id == clean.id) clean else it }.sortedByDescending { it.updatedAt }
        save()
    }

    @Synchronized
    fun delete(id: Long) {
        _items.value = _items.value.filterNot { it.id == id }
        runCatching { File(root, id.toString()).deleteRecursively() }
        save()
    }

    /** 프로젝트에 참고 자료 파일을 복사해 넣는다. 코드 파일도 참고 자료로는 허용(프롬프트에 텍스트로 첨부). */
    @Synchronized
    fun addFile(projectId: Long, rawName: String, bytes: ByteArray): String? {
        val p = _items.value.firstOrNull { it.id == projectId } ?: return null
        val safe = LibraryCodec.uniqueName(p.files.toSet(), LibraryCodec.safeName(rawName, "reference.txt"))
        val target = File(dirOf(projectId), safe)
        runCatching { target.writeBytes(bytes) }.onFailure { return null }
        update(p.copy(files = p.files + safe))
        return safe
    }

    @Synchronized
    fun removeFile(projectId: Long, name: String) {
        val p = _items.value.firstOrNull { it.id == projectId } ?: return
        runCatching { File(dirOf(projectId), name).delete() }
        update(p.copy(files = p.files.filterNot { it == name }))
    }

    /** 프로젝트 참고 자료를 (이름, 내용) 목록으로 읽는다. 텍스트가 아닌 파일은 내용을 비워 둔다. */
    fun readFiles(p: Project): List<Pair<String, String>> = p.files.map { name ->
        val f = File(dirOf(p.id), name)
        val text = if (ProjectContext.isTextFile(name) && f.isFile && f.length() <= 400_000) {
            runCatching { f.readText() }.getOrDefault("")
        } else ""
        name to text
    }

    /** 지금 프로젝트에 들어가는 맥락 블록 (지시사항 + 참고 자료) */
    fun contextBlock(p: Project?): String {
        if (p == null) return ""
        val refs = ProjectContext.clipFiles(readFiles(p))
        return ProjectContext.promptBlock(p.name, p.instructions, refs)
    }
}
