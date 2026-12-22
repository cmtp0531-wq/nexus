package com.nexus.agent.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope

/** 1.0.52 — 스트리밍 경주 결과. [partial] 이면 받는 도중 끊겨 여기까지만 받은 글이다 */
class StreamRaceResult<T>(val item: T, val text: String, val firstTokenMs: Long, val partial: Boolean)

/** 1.0.52 — 경주 시간 설정 */
data class StreamRaceTiming(
    /** 첫 글자가 이 시간 안에 안 나오면 다음 모델도 함께 부른다 */
    val hedgeMs: Long,
    /** 두 번째 백업부터의 간격 */
    val nextHedgeMs: Long = 1_300L,
    val maxParallel: Int = 3,
    /** 첫 글자를 끝까지 기다리는 한도 (넘으면 그 모델만 실패 처리) */
    val firstTokenTimeoutMs: Long,
    /** 첫 글자 이후 전체 한도 */
    val totalMs: Long,
    /** 첫 글자 이후 조각이 이 시간 동안 안 오면 멈춘 것으로 본다 */
    val stallMs: Long = 60_000L,
)

/**
 * 1.0.52 — 여러 모델의 스트림을 겨루게 하고 **먼저 글자를 내는 쪽**을 쓰는 순수 코루틴 로직 (안드로이드 의존성 없음).
 *
 * 예전 구현은 모델 하나가 오류(404·429)를 내면 `coroutineScope` 전체가 함께 취소돼 다음 모델로 넘어가지 못했다.
 * 여기서는 시도마다 독립이라, 한 모델이 실패하면 기다리지 않고 곧바로 다음 모델이 뛴다.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object StreamRace {

    private class Run<T>(val item: T, val startedAt: Long) {
        lateinit var job: Job
        val text = StringBuilder()
    }

    private sealed interface Event<T> {
        val run: Run<T>
        class Delta<T>(override val run: Run<T>, val text: String) : Event<T>
        class Done<T>(override val run: Run<T>, val result: Result<String>) : Event<T>
    }

    /** 이만큼 받은 뒤 끊기면 버리지 않고 이어쓰기 재료로 돌려준다 */
    const val KEEP_PARTIAL_CHARS = 80

    /** 모두 실패하면 null. 실패 이유는 [onFail] 로 하나씩 알린다 (경주에서 져서 멈춘 모델은 실패가 아니다). */
    suspend fun <T> run(
        items: List<T>,
        timing: StreamRaceTiming,
        now: () -> Long = { System.nanoTime() / 1_000_000 },
        firstTokenTimeoutOf: (T) -> Long = { timing.firstTokenTimeoutMs },
        onStart: (T) -> Unit = {},
        onFail: (T, Throwable) -> Unit = { _, _ -> },
        onHedge: (slow: T, next: T) -> Unit = { _, _ -> },
        onLose: (T, Long) -> Unit = { _, _ -> },
        onRestart: () -> Unit = {},
        onDelta: suspend (String) -> Unit,
        open: suspend (T, suspend (String) -> Unit) -> String,
    ): StreamRaceResult<T>? = supervisorScope {
        val events = Channel<Event<T>>(Channel.UNLIMITED)
        val queue = ArrayDeque(items)
        val active = mutableListOf<Run<T>>()
        var winner: Run<T>? = null
        var firstMs = 0L
        var lastStart = 0L
        var lastDelta = 0L

        fun start() {
            val run = Run(queue.removeFirst(), now())
            lastStart = run.startedAt
            active += run
            onStart(run.item)
            run.job = launch {
                val result = try {
                    Result.success(open(run.item) { d -> if (d.isNotEmpty()) events.send(Event.Delta(run, d)) })
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive() // 경주에서 져 취소된 것이면 조용히 끝낸다
                    Result.failure(LlmException(ErrType.NETWORK, "응답 시간 초과"))
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                events.trySend(Event.Done(run, result))
            }
        }

        /** 실패한 우승자·시도를 정리한다 */
        fun drop(run: Run<T>, why: Throwable) {
            active -= run
            run.job.cancel()
            onFail(run.item, why)
        }

        suspend fun crown(run: Run<T>) {
            winner = run
            firstMs = now() - run.startedAt
            // 진 모델은 고장이 아니므로, 우승자가 도중에 끊기면 다시 뛸 수 있게 줄 앞에 돌려놓는다
            active.filter { it !== run }.reversed().forEach {
                onLose(it.item, now() - it.startedAt)
                it.job.cancel()
                queue.addFirst(it.item)
            }
            active.retainAll { it === run }
            onDelta(run.text.toString())
        }

        fun finish(run: Run<T>, text: String, partial: Boolean): StreamRaceResult<T> {
            coroutineContext.cancelChildren()
            return StreamRaceResult(run.item, text, firstMs, partial)
        }

        while (true) {
            if (active.isEmpty()) {
                if (queue.isEmpty()) return@supervisorScope null
                start()
            }
            val t = now()
            val w = winner
            val canHedge = w == null && queue.isNotEmpty() && active.size < timing.maxParallel
            val hedgeAt = lastStart + if (active.size <= 1) timing.hedgeMs else timing.nextHedgeMs
            val wakeAt = if (w != null) minOf(w.startedAt + firstMs + timing.totalMs, lastDelta + timing.stallMs)
            else minOf(active.minOf { it.startedAt + firstTokenTimeoutOf(it.item) }, if (canHedge) hedgeAt else Long.MAX_VALUE)

            val ev: Event<T>? = events.tryReceive().getOrNull() ?: select {
                events.onReceive { it }
                onTimeout((wakeAt - t).coerceAtLeast(0L)) { null }
            }

            if (ev == null) {
                val cur = now()
                if (w != null) {
                    if (cur < wakeAt) continue
                    val text = w.text.toString()
                    drop(w, LlmException(ErrType.NETWORK, "응답이 도중에 멈춤"))
                    winner = null
                    if (text.trim().length >= KEEP_PARTIAL_CHARS) return@supervisorScope finish(w, text, true)
                    onRestart()
                    continue
                }
                active.filter { cur - it.startedAt >= firstTokenTimeoutOf(it.item) }.forEach {
                    drop(it, LlmException(ErrType.NETWORK, "응답이 ${firstTokenTimeoutOf(it.item) / 1000}초 넘게 없음"))
                }
                if (active.isNotEmpty() && canHedge && cur >= hedgeAt) {
                    val slow = active.last().item
                    val next = queue.first()
                    start()
                    onHedge(slow, next)
                }
                continue
            }

            val run = ev.run
            if (run !in active) continue
            when (ev) {
                is Event.Delta -> {
                    run.text.append(ev.text)
                    lastDelta = now()
                    if (winner === run) onDelta(ev.text)
                    else if (run.text.isNotBlank()) crown(run)
                }
                is Event.Done -> {
                    val text = ev.result.getOrNull()
                    if (text != null && text.isNotBlank()) {
                        if (winner !== run) {
                            if (run.text.isBlank()) { run.text.setLength(0); run.text.append(text) }
                            crown(run)
                        }
                        return@supervisorScope finish(run, text, false)
                    }
                    drop(run, ev.result.exceptionOrNull() ?: LlmException(ErrType.EMPTY, "응답이 비어 있음"))
                    if (winner === run) {
                        winner = null
                        if (run.text.trim().length >= KEEP_PARTIAL_CHARS) {
                            return@supervisorScope finish(run, run.text.toString(), true)
                        }
                        onRestart()
                    } else if (queue.isNotEmpty() && active.isNotEmpty() && active.size < timing.maxParallel) {
                        start() // 실패가 확인되면 헤지 시간을 기다리지 않고 바로 다음 모델
                    }
                }
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }
}

/**
 * 1.0.52 — 출력 한도에 걸려 잘린 긴 답(코드·보고서)을 이어 붙이는 순수 로직.
 * 마지막 줄은 반쯤 쓰였을 수 있어 온전한 줄까지만 남기고, 그다음부터 이어 쓰게 한다.
 */
object LongAnswer {
    const val MAX_PARTS = 5
    private const val MAX_OVERLAP = 600

    /** 이어쓰기 기준점: 끝 줄이 잘렸을 수 있으므로 마지막 줄바꿈까지만 남긴다 (한 줄이 아주 길면 그대로) */
    fun keep(text: String): String {
        val i = text.lastIndexOf('\n')
        return if (i > 0 && text.length - i <= 1_500) text.substring(0, i + 1) else text
    }

    /** 코드 블록이 열린 채로 끝났는가 */
    fun insideFence(text: String): Boolean = Regex("(?m)^\\s*```").findAll(text).count() % 2 == 1

    fun continueBlock(kept: String): String = buildString {
        append("\n\n# 이어쓰기 (중요)\n")
        append("아래 <이미_쓴_부분> 은 네가 방금 쓰다가 길이 한도로 끊긴 답의 앞부분이다. 마지막 글자 바로 다음부터 이어서 끝까지 써라.\n")
        append("- 이미 쓴 내용을 반복하거나 인사·설명을 덧붙이지 마라. 첫 글자부터 바로 이어지는 내용이어야 한다.\n")
        if (insideFence(kept)) append("- 지금은 코드 블록 안이다. ``` 를 새로 열지 말고 코드만 이어 쓰고, 코드가 끝나면 ``` 로 닫아라.\n")
        append("<이미_쓴_부분>\n").append(kept).append("</이미_쓴_부분>")
    }

    /** 앞부분과 이어진 부분을 합친다: 새로 연 코드 펜스와 겹쳐 쓴 앞부분을 걷어낸다 */
    fun join(kept: String, next: String): String {
        var n = next
        if (insideFence(kept)) n = n.replace(Regex("^\\s*```[A-Za-z0-9_+.#-]*[ \\t]*\\r?\\n"), "")
        val max = minOf(MAX_OVERLAP, kept.length, n.length)
        for (len in max downTo 12) {
            if (kept.regionMatches(kept.length - len, n, 0, len)) return kept + n.substring(len)
        }
        // 줄바꿈으로 끝난 앞부분에 빈 줄이 또 붙는 것만 정리한다 (들여쓰기는 지킨다)
        if (kept.endsWith("\n")) n = n.removePrefix("\r\n").removePrefix("\n")
        return kept + n
    }
}
