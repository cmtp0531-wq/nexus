package com.nexus.agent.data

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.46 — 앱 강제 종료(크래시) 원인 추적용 마지막 크래시 기록.
 *
 * 전역 `UncaughtExceptionHandler` 와 `appScope` 의 `CoroutineExceptionHandler` 가
 * 여기에 시각·종류·스레드·전체 스택트레이스를 남긴다. 저장 위치는 `filesDir/last_crash.txt`.
 */
object CrashLog {
    const val FILE_NAME = "last_crash.txt"
    const val MAX_CHARS = 20_000

    /** 사람이 읽기 좋은 한 덩어리 텍스트로 포맷한다 (순수 함수 · 단위 테스트 대상) */
    fun format(kind: String, t: Throwable, now: Long = System.currentTimeMillis(), threadName: String = Thread.currentThread().name): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA).format(Date(now))
        val body = buildString {
            append("=== NOX crash ===\n")
            append("time: ").append(time).append('\n')
            append("kind: ").append(kind).append('\n')
            append("thread: ").append(threadName).append('\n')
            append("error: ").append(t.javaClass.name).append(": ").append(t.message.orEmpty()).append('\n')
            append(t.stackTraceToString())
        }
        return if (body.length > MAX_CHARS) body.take(MAX_CHARS) else body
    }

    /** filesDir/last_crash.txt 에 덮어쓴다 (실패해도 절대 앱을 죽이지 않는다) */
    fun write(dir: File, text: String): Boolean = runCatching {
        if (!dir.exists()) dir.mkdirs()
        File(dir, FILE_NAME).writeText(text)
        true
    }.getOrDefault(false)

    fun read(dir: File): String = runCatching {
        val f = File(dir, FILE_NAME)
        if (f.isFile) f.readText() else ""
    }.getOrDefault("")
}
