package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 1.0.23 — 예약 반복 방식 */
enum class RepeatMode(val label: String) {
    ONCE("한 번"), DAILY("매일"), WEEKDAYS("평일"), WEEKENDS("주말")
}

/** 예약 작업 하나: 정해진 시각에 프롬프트를 실행하고 결과를 대화방에 남긴다. */
data class Schedule(
    val id: Long,
    val title: String,
    val prompt: String,
    val hour: Int,
    val minute: Int,
    val repeat: RepeatMode = RepeatMode.ONCE,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastRunAt: Long = 0L,
    val nextRunAt: Long = 0L,
    val lastResult: String = "",
    val runCount: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("prompt", prompt).put("hour", hour).put("minute", minute)
        .put("repeat", repeat.name).put("enabled", enabled).put("createdAt", createdAt)
        .put("lastRunAt", lastRunAt).put("nextRunAt", nextRunAt).put("lastResult", lastResult).put("runCount", runCount)

    companion object {
        fun fromJson(o: JSONObject): Schedule? {
            val id = o.optLong("id")
            if (id == 0L) return null
            val rep = runCatching { RepeatMode.valueOf(o.optString("repeat").uppercase()) }.getOrNull() ?: RepeatMode.ONCE
            return Schedule(
                id = id,
                title = o.optString("title").trim().take(40).ifBlank { "예약" },
                prompt = o.optString("prompt").take(2000),
                hour = o.optInt("hour", 9).coerceIn(0, 23),
                minute = o.optInt("minute", 0).coerceIn(0, 59),
                repeat = rep,
                enabled = o.optBoolean("enabled", true),
                createdAt = o.optLong("createdAt"),
                lastRunAt = o.optLong("lastRunAt"),
                nextRunAt = o.optLong("nextRunAt"),
                lastResult = o.optString("lastResult").take(400),
                runCount = o.optInt("runCount"),
            )
        }
    }
}

object ScheduleCodec {
    fun encode(list: List<Schedule>): String {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun decode(json: String): List<Schedule> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { Schedule.fromJson(it) } }
            .sortedByDescending { it.createdAt }
    } catch (e: Exception) {
        emptyList()
    }
}

/** 다음 실행 시각 계산 (순수 로직 · 단위 테스트 대상) */
object ScheduleMath {

    fun isWeekday(dow: Int): Boolean = dow != Calendar.SATURDAY && dow != Calendar.SUNDAY

    /** [now] 기준 다음 실행 시각(ms). 꺼져 있으면 null. */
    fun nextRun(s: Schedule, now: Long, tz: TimeZone = TimeZone.getDefault()): Long? {
        if (!s.enabled) return null
        val h = s.hour.coerceIn(0, 23)
        val m = s.minute.coerceIn(0, 59)
        val c = Calendar.getInstance(tz).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
        var guard = 0
        while (guard < 10) {
            val dow = c.get(Calendar.DAY_OF_WEEK)
            val ok = when (s.repeat) {
                RepeatMode.ONCE, RepeatMode.DAILY -> true
                RepeatMode.WEEKDAYS -> isWeekday(dow)
                RepeatMode.WEEKENDS -> !isWeekday(dow)
            }
            if (ok) break
            c.add(Calendar.DAY_OF_MONTH, 1)
            guard++
        }
        return c.timeInMillis
    }

    /** 실행이 끝난 뒤의 예약 상태를 돌려준다. 한 번짜리는 실행 후 꺼진다. */
    fun afterRun(s: Schedule, result: String, at: Long, tz: TimeZone = TimeZone.getDefault()): Schedule {
        val once = s.repeat == RepeatMode.ONCE
        val next = if (once || !s.enabled) 0L else nextRun(s.copy(enabled = true), at + 1000L, tz) ?: 0L
        return s.copy(
            enabled = if (once) false else s.enabled,
            lastRunAt = at,
            lastResult = result.trim().take(400),
            runCount = s.runCount + 1,
            nextRunAt = next,
        )
    }

    /** 화면 표시용 시각: 예) 07:00 · 매일 */
    fun timeText(s: Schedule): String = "%02d:%02d".format(s.hour.coerceIn(0, 23), s.minute.coerceIn(0, 59))

    fun repeatText(s: Schedule): String = s.repeat.label

    /** 다음 실행 안내: 예) 내일 07:00 · 매일 / 12월 22일 (화) 07:00 · 한 번 */
    fun nextRunLabel(nextRunAt: Long, repeat: RepeatMode, now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): String {
        if (nextRunAt <= 0L) return "꺼짐"
        val fmtDay = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = tz }
        val cAt = Calendar.getInstance(tz).apply { timeInMillis = nextRunAt }
        val cNow = Calendar.getInstance(tz).apply { timeInMillis = now }
        val day = fmtDay.format(cAt.time)
        val today = fmtDay.format(cNow.time)
        val tomorrow = Calendar.getInstance(tz).apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, 1) }.let { fmtDay.format(it.time) }
        val dayText = when (day) {
            today -> "오늘"
            tomorrow -> "내일"
            else -> SimpleDateFormat("M월 d일 (E)", Locale.KOREAN).apply { timeZone = tz }.format(Date(nextRunAt))
        }
        val time = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }.format(Date(nextRunAt))
        return "$dayText $time · ${repeat.label}"
    }
}

class ScheduleStore(context: Context) {
    private val file = File(context.filesDir, "schedules.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Schedule>> = _items

    private fun load(): List<Schedule> = runCatching {
        if (!file.exists()) emptyList() else ScheduleCodec.decode(file.readText())
    }.getOrDefault(emptyList())

    private fun save() { runCatching { file.writeText(ScheduleCodec.encode(_items.value)) } }

    private fun nextId(): Long = maxOf(System.currentTimeMillis(), (_items.value.maxOfOrNull { it.id } ?: 0L) + 1)

    @Synchronized
    fun add(
        title: String, prompt: String, hour: Int, minute: Int, repeat: RepeatMode,
        now: Long = System.currentTimeMillis(), firstAt: Long? = null,
    ): Schedule {
        val base = Schedule(
            id = nextId(),
            title = title.trim().take(40).ifBlank { "예약" },
            prompt = prompt.trim().take(2000),
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            repeat = repeat,
            enabled = true,
            createdAt = now,
        )
        // 1.0.24 — "내일 아침 8시"처럼 첫 실행 날짜가 지정되면 그 시각(firstAt)을 그대로 쓴다
        val s = base.copy(nextRunAt = firstAt?.takeIf { it > now } ?: (ScheduleMath.nextRun(base, now) ?: 0L))
        _items.value = (listOf(s) + _items.value).sortedByDescending { it.createdAt }
        save()
        return s
    }

    @Synchronized
    fun update(s: Schedule) {
        val now = System.currentTimeMillis()
        val withNext = when {
            !s.enabled -> s.copy(nextRunAt = 0L)
            // 한 번짜리 예약은 다음 실행 시각이 아직 미래면(예: 내일 아침) 그 날짜를 유지한다
            s.repeat == RepeatMode.ONCE && s.nextRunAt > now -> s
            else -> s.copy(nextRunAt = ScheduleMath.nextRun(s, now) ?: s.nextRunAt)
        }
        _items.value = _items.value.map { if (it.id == withNext.id) withNext else it }
        save()
    }

    @Synchronized
    fun recordRun(id: Long, result: String, at: Long = System.currentTimeMillis()): Schedule? {
        val cur = _items.value.firstOrNull { it.id == id } ?: return null
        val next = ScheduleMath.afterRun(cur, result, at)
        _items.value = _items.value.map { if (it.id == id) next else it }
        save()
        return next
    }

    @Synchronized
    fun delete(id: Long) {
        _items.value = _items.value.filterNot { it.id == id }
        save()
    }

    @Synchronized
    fun clear() { _items.value = emptyList(); save() }

    fun find(id: Long): Schedule? = _items.value.firstOrNull { it.id == id }
}
