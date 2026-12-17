package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 한 단계의 실행 기록 */
data class StepLog(
    val n: Int,
    val thought: String,
    val action: String,
    val args: String,
    val observation: String,
    val model: String,
    val ms: Long,
    val ok: Boolean,
) {
    fun toJson() = JSONObject()
        .put("n", n).put("thought", thought).put("action", action).put("args", args)
        .put("obs", observation).put("model", model).put("ms", ms).put("ok", ok)

    companion object {
        fun fromJson(o: JSONObject) = StepLog(
            o.optInt("n"), o.optString("thought"), o.optString("action"), o.optString("args"),
            o.optString("obs"), o.optString("model"), o.optLong("ms"), o.optBoolean("ok", true)
        )
    }
}

/** 끝난 작업 하나의 기록 */
data class TaskRecord(
    val id: Long,
    val goal: String,
    val result: String,
    val status: String,          // done | failed | stopped
    val steps: List<StepLog>,
    val startedAt: Long,
    val endedAt: Long,
) {
    fun toJson(): JSONObject {
        val arr = JSONArray(); steps.forEach { arr.put(it.toJson()) }
        return JSONObject().put("id", id).put("goal", goal).put("result", result).put("status", status)
            .put("steps", arr).put("start", startedAt).put("end", endedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): TaskRecord {
            val arr = o.optJSONArray("steps") ?: JSONArray()
            return TaskRecord(
                o.optLong("id"), o.optString("goal"), o.optString("result"), o.optString("status"),
                (0 until arr.length()).map { StepLog.fromJson(arr.getJSONObject(it)) },
                o.optLong("start"), o.optLong("end")
            )
        }
    }
}

/** 작업 기록 (최근 100개, 앱 내부 저장소의 JSON 파일) */
class HistoryStore(context: Context) {
    private val file = File(context.filesDir, "history.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<TaskRecord>> = _items

    private fun load(): List<TaskRecord> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { TaskRecord.fromJson(arr.getJSONObject(it)) }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(r: TaskRecord) {
        val rec = if (_items.value.any { it.id == r.id }) r.copy(id = (_items.value.maxOf { it.id }) + 1) else r
        val list = (listOf(rec) + _items.value).take(100)
        _items.value = list
        save(list)
    }

    @Synchronized
    fun delete(id: Long) {
        val list = _items.value.filterNot { it.id == id }
        _items.value = list
        save(list)
    }

    @Synchronized
    fun clear() {
        _items.value = emptyList()
        save(emptyList())
    }

    private fun save(list: List<TaskRecord>) {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }
}

/** 사용자 기억 (AI 가 매번 참고하는 짧은 메모) */
data class MemoryItem(val id: Long, val text: String, val time: Long)

class MemoryStore(context: Context) {
    private val file = File(context.filesDir, "memory.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<MemoryItem>> = _items

    private fun load(): List<MemoryItem> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                MemoryItem(o.optLong("id"), o.optString("text"), o.optLong("time"))
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(text: String) {
        val t = text.trim()
        if (t.isEmpty() || _items.value.any { it.text == t }) return
        val id = maxOf(System.currentTimeMillis(), (_items.value.maxOfOrNull { it.id } ?: 0L) + 1)
        val list = _items.value + MemoryItem(id, t.take(300), System.currentTimeMillis())
        _items.value = list.takeLast(60)
        save()
    }

    @Synchronized
    fun delete(id: Long) {
        _items.value = _items.value.filterNot { it.id == id }
        save()
    }

    @Synchronized
    fun clear() {
        _items.value = emptyList()
        save()
    }

    private fun save() {
        val arr = JSONArray()
        _items.value.forEach { arr.put(JSONObject().put("id", it.id).put("text", it.text).put("time", it.time)) }
        file.writeText(arr.toString())
    }
}
