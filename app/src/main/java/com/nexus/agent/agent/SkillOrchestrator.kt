package com.nexus.agent.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.0.76 — 병렬 멀티 워커 & 백그라운드 오케스트레이션 · 자율 진화/품질 보증 (스킬 #49~#58 · #101~#108 · #110).
 *  - [ParallelWorkerPool]  : 3~5개 리서치 워커를 async(Dispatchers.IO) 로 동시 실행하고 결과를 취합
 *  - [SingleScreenGuard]   : 화면 조작 명령을 Mutex 로 직렬화 (동시 화면 조작 0건)
 *  - [QualityGate]         : 루브릭 키워드 기반 품질 점수화 + 미달 시 보완 라운드
 *  - [CheckpointStore]     : 장기 작업 중단·이어하기
 *  - [fallbackRetry]       : 실패 자동 재시도 & 대안 경로 폴백
 *  - [ProgressBoard] · [Telemetry] · [HallucinationGuard] · [StyleFilter] · [CodingLessons]
 *  - 모두 순수 Kotlin (파일 저장만 java.io) → 단위 테스트 대상
 */
object ParallelWorkerPool {

    data class WorkerTask(val id: String, val label: String, val run: suspend () -> String)
    data class WorkerResult(val id: String, val label: String, val ok: Boolean, val output: String, val error: String, val elapsedMs: Long)

    const val MIN_WORKERS = 3
    const val MAX_WORKERS = 5

    /** 작업들을 최대 [maxWorkers] 개씩 동시에 실행하고 입력 순서대로 결과를 돌려준다 */
    suspend fun run(tasks: List<WorkerTask>, maxWorkers: Int = MAX_WORKERS, timeoutMs: Long = 20_000L): List<WorkerResult> = coroutineScope {
        val limit = maxWorkers.coerceIn(1, MAX_WORKERS)
        val gate = kotlinx.coroutines.sync.Semaphore(limit)
        tasks.map { t ->
            async(Dispatchers.IO) {
                gate.acquire()
                val started = System.nanoTime()
                try {
                    val out = withTimeoutOrNull(timeoutMs) { t.run() }
                    val ms = (System.nanoTime() - started) / 1_000_000
                    if (out == null) WorkerResult(t.id, t.label, false, "", "시간 초과(${timeoutMs}ms)", ms)
                    else WorkerResult(t.id, t.label, true, out, "", ms)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val ms = (System.nanoTime() - started) / 1_000_000
                    WorkerResult(t.id, t.label, false, "", e.message ?: e.javaClass.simpleName, ms)
                } finally {
                    gate.release()
                }
            }
        }.awaitAll().also { /* 결과 취합 */ }
    }

    /** 결과를 "## 라벨\n내용" 형태로 취합 (실패 워커는 표시만) */
    fun merge(results: List<WorkerResult>): String = results.joinToString("\n\n") { r ->
        if (r.ok) "## ${r.label}\n${r.output.trim()}" else "## ${r.label}\n(실패: ${r.error})"
    }

    fun successCount(results: List<WorkerResult>): Int = results.count { it.ok }
}

/** #53 — 안드로이드 화면 조작 안전 큐: 한 번에 하나씩만 실행해 화면 충돌을 막는다 */
class SingleScreenGuard {
    private val mutex = Mutex()
    private val active = AtomicInteger(0)
    private val maxSeen = AtomicInteger(0)
    private val completed = AtomicInteger(0)

    /** 동시에 실행 중인 화면 명령 수 (테스트용) */
    val concurrent: Int get() = active.get()
    val maxConcurrent: Int get() = maxSeen.get()
    val completedCount: Int get() = completed.get()

    suspend fun <T> run(label: String = "", block: suspend () -> T): T = mutex.withLock {
        val now = active.incrementAndGet()
        maxSeen.updateAndGet { maxOf(it, now) }
        try {
            block()
        } finally {
            active.decrementAndGet()
            completed.incrementAndGet()
        }
    }
}

/** #56 · #103 — 결과물 품질 점수화 게이트 */
object QualityGate {

    data class Criterion(val id: String, val label: String, val keywords: List<String>, val weight: Double = 1.0, val required: Boolean = false)

    data class Score(val total: Int, val passed: Boolean, val hit: List<String>, val missing: List<String>, val requiredMissing: List<String>)

    /** 키워드 중 하나라도 결과물에 있으면 해당 기준 통과. 가중 평균 0~100 + 필수 기준 미달 시 탈락 */
    fun score(text: String, rubric: List<Criterion>, passScore: Int = 70): Score {
        if (rubric.isEmpty()) return Score(100, true, emptyList(), emptyList(), emptyList())
        val lower = text.lowercase()
        val hit = mutableListOf<String>(); val missing = mutableListOf<String>(); val reqMissing = mutableListOf<String>()
        var got = 0.0; var all = 0.0
        for (c in rubric) {
            all += c.weight
            val ok = c.keywords.isEmpty() || c.keywords.any { lower.contains(it.lowercase()) }
            if (ok) { hit += c.label; got += c.weight }
            else { missing += c.label; if (c.required) reqMissing += c.label }
        }
        val total = if (all <= 0.0) 100 else ((got / all) * 100).toInt().coerceIn(0, 100)
        return Score(total, total >= passScore && reqMissing.isEmpty(), hit, missing, reqMissing)
    }

    /** 스킬 루브릭을 기준으로 변환 */
    fun fromSkill(skill: SkillSpec): List<Criterion> = skill.rubric.mapIndexed { i, r ->
        // 루브릭 문구의 핵심 단어들을 키워드로 뽑는다 (공백/기호 분리, 2자 이상)
        val keys = r.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.take(4)
        Criterion("${skill.id}_$i", r, keys, required = i == 0)
    }

    /**
     * 품질 게이트 루프: 초안 채점 → 기준 미달이면 [improve] 로 보완 → 재채점 (최대 [maxRounds]).
     * 반환이 (최종 텍스트, 최종 점수, 라운드 로그)
     */
    suspend fun runLoop(
        initial: String,
        rubric: List<Criterion>,
        passScore: Int = 70,
        maxRounds: Int = 2,
        improve: suspend (text: String, missing: List<String>, round: Int) -> String,
    ): Triple<String, Score, List<String>> {
        var text = initial
        var sc = score(text, rubric, passScore)
        val log = mutableListOf("1차: ${sc.total}점 (${if (sc.passed) "통과" else "미달: " + sc.missing.joinToString(", ")})")
        var round = 0
        while (!sc.passed && round < maxRounds) {
            round++
            val next = runCatching { improve(text, sc.missing, round) }.getOrElse { if (it is CancellationException) throw it; text }
            if (next.isNotBlank()) text = next
            sc = score(text, rubric, passScore)
            log += "${round + 1}차: ${sc.total}점 (${if (sc.passed) "통과" else "미달: " + sc.missing.joinToString(", ")})"
        }
        return Triple(text, sc, log)
    }
}

/** #54 — 실패 자동 재시도 & 대안 경로 전환 */
object FallbackRetry {
    data class Result<T>(val value: T?, val source: String, val log: List<String>, val ok: Boolean)

    suspend fun <T> run(
        sources: List<Pair<String, suspend () -> T>>,
        attemptsPerSource: Int = 2,
        backoffMs: Long = 20L,
        isSuccess: (T) -> Boolean = { true },
    ): Result<T> {
        val log = mutableListOf<String>()
        for ((name, call) in sources) {
            for (attempt in 1..attemptsPerSource) {
                try {
                    val v = call()
                    if (isSuccess(v)) {
                        log += "$name 시도 $attempt 성공"
                        return Result(v, name, log, true)
                    }
                    log += "$name 시도 $attempt 결과 불충분 → 다음"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log += "$name 시도 $attempt 실패: ${e.message ?: e.javaClass.simpleName}"
                }
                if (attempt < attemptsPerSource) delay(backoffMs * (1L shl (attempt - 1)))
            }
        }
        return Result(null, "없음", log, false)
    }
}

/** #55 — 장기 작업 중단·이어하기 체크포인트 (파일 저장 · 재개 시 완료 단계 건너뛰기) */
class CheckpointStore(private val file: File? = null) {
    private val done = LinkedHashMap<String, String>()

    fun save(step: String, value: String) {
        done[step] = value
        file?.let { f ->
            runCatching {
                f.parentFile?.mkdirs()
                val sb = StringBuilder()
                for ((k, v) in done) sb.append(k).append('\t').append(v.replace("\n", "\\n").replace("\t", " ")).append('\n')
                f.writeText(sb.toString())
            }
        }
    }

    fun load(): CheckpointStore {
        if (done.isNotEmpty()) return this
        file?.takeIf { it.isFile }?.let { f ->
            runCatching {
                f.readLines().forEach { line ->
                    val k = line.substringBefore('\t'); val v = line.substringAfter('\t', "")
                    if (k.isNotBlank()) done[k] = v.replace("\\n", "\n")
                }
            }
        }
        return this
    }

    fun isDone(step: String): Boolean = done.containsKey(step)
    fun get(step: String): String? = done[step]
    fun completed(): List<String> = done.keys.toList()
    fun remaining(steps: List<String>): List<String> = steps.filter { !done.containsKey(it) }
    fun clear() { done.clear(); file?.delete() }

    /** 완료된 단계는 건너뛰고 남은 단계만 실행 */
    suspend fun <T> resume(steps: List<String>, stepFn: suspend (String) -> T): List<T> {
        val out = mutableListOf<T>()
        for (s in remaining(steps)) { out += stepFn(s); save(s, "done") }
        return out
    }
}

/** #51 — 단계별 작업 진행률 대시보드 (실시간 상태) */
class ProgressBoard {
    enum class State { WAITING, RUNNING, DONE, FAILED }
    data class Item(val id: String, val label: String, val state: State, val note: String = "", val percent: Int = 0)
    private val items = LinkedHashMap<String, Item>()

    fun plan(steps: List<Pair<String, String>>) { steps.forEach { (id, label) -> items[id] = Item(id, label, State.WAITING, "대기", 0) } }
    fun start(id: String) { items[id] = (items[id] ?: Item(id, id, State.WAITING)).copy(state = State.RUNNING, note = "진행 중", percent = 10) }
    fun update(id: String, percent: Int, note: String) { items[id] = (items[id] ?: Item(id, id, State.WAITING)).copy(state = State.RUNNING, percent = percent.coerceIn(0, 100), note = note) }
    fun done(id: String, note: String = "완료") { items[id] = (items[id] ?: Item(id, id, State.WAITING)).copy(state = State.DONE, percent = 100, note = note) }
    fun fail(id: String, note: String) { items[id] = (items[id] ?: Item(id, id, State.WAITING)).copy(state = State.FAILED, note = note) }
    fun snapshot(): List<Item> = items.values.toList()
    fun percent(): Int = if (items.isEmpty()) 0 else items.values.sumOf { it.percent } / items.size
    fun render(): String = buildString {
        appendLine("진행률 ${percent()}%")
        items.values.forEach { i ->
            val mark = when (i.state) { State.DONE -> "✅"; State.RUNNING -> "⏳"; State.FAILED -> "❌"; State.WAITING -> "·" }
            appendLine("$mark ${i.label} — ${i.note}")
        }
    }.trim()
}

/** #106 — 스킬 실행 텔레메트리 (성공률/속도 추적) */
class SkillTelemetry {
    data class Stat(val calls: Int, val ok: Int, val totalMs: Long) {
        val successRate: Double get() = if (calls == 0) 0.0 else ok.toDouble() / calls
        val avgMs: Long get() = if (calls == 0) 0L else totalMs / calls
    }
    private val map = ConcurrentHashMap<String, Stat>()

    fun record(skillId: String, elapsedMs: Long, ok: Boolean) {
        map.compute(skillId) { _, old ->
            val s = old ?: Stat(0, 0, 0)
            Stat(s.calls + 1, s.ok + if (ok) 1 else 0, s.totalMs + elapsedMs.coerceAtLeast(0))
        }
    }
    fun stat(skillId: String): Stat = map[skillId] ?: Stat(0, 0, 0)
    fun all(): Map<String, Stat> = map.toMap()
    /** 느리거나 실패가 잦은 개선 후보 */
    fun weakSpots(): List<String> = map.entries.filter { it.value.calls >= 2 && (it.value.successRate < 0.8 || it.value.avgMs > 8_000) }
        .sortedBy { it.value.successRate }.map { it.key }
    fun summary(): String = if (map.isEmpty()) "기록 없음" else map.entries.sortedByDescending { it.value.calls }.joinToString("\n") {
        "${it.key}: ${it.value.calls}회 · 성공률 ${(it.value.successRate * 100).toInt()}% · 평균 ${it.value.avgMs}ms"
    }
}

/** #104 — 할루시네이션(출처 없는 수치·단정·인용) 감지기 */
object HallucinationGuard {
    data class Warning(val sentence: String, val reason: String, val severity: String)
    private val cite = Regex("\\[\\d{1,3}]|\\([^)]{0,30}\\d{4}[^)]{0,10}\\)|출처|DOI|doi\\.org|http")
    private val number = Regex("\\d+(?:\\.\\d+)?\\s*(?:%|명|개|원|배|년|월|일|건|억|만|조|km|kg|GB|MB|회)")
    private val absolute = Regex("(무조건|100%|절대|반드시|전부|모두가|항상 그렇다|틀림없)")
    private val pretend = Regex("(논문에 따르면|연구에 따르면|조사에 따르면|보고서에 따르면|통계에 따르면)")

    fun scan(text: String): List<Warning> {
        val out = mutableListOf<Warning>()
        text.replace(Regex("```[\\s\\S]*?```"), " ").split(Regex("(?<=[.!?。])\\s+|\\n+")).forEach { raw ->
            val s = raw.trim()
            if (s.length < 8) return@forEach
            val hasCite = cite.containsMatchIn(s)
            when {
                pretend.containsMatchIn(s) && !hasCite -> out += Warning(s.take(120), "'~에 따르면' 인용인데 실제 출처가 없습니다", "high")
                number.containsMatchIn(s) && !hasCite -> out += Warning(s.take(120), "출처 없는 수치 — 근거 자료 번호가 없습니다", "high")
                absolute.containsMatchIn(s) -> out += Warning(s.take(120), "과도한 단정 표현 — 예외·근거를 함께 적으세요", "medium")
            }
        }
        return out.take(12)
    }

    fun hasHighRisk(text: String): Boolean = scan(text).any { it.severity == "high" }

    fun report(warnings: List<Warning>): String = if (warnings.isEmpty()) "위험 없음" else warnings.joinToString("\n") { "⚠ [${it.severity}] ${it.reason}: ${it.sentence}" }
}

/** #105 — 응답 스타일 일관성 필터 (메타 발언·역할극·과한 서두 제거) */
object StyleFilter {
    private val prefix = Regex("^(?:네[,!.]?\\s*)?(?:제가|저는).{0,24}(?:도와드리겠습니다|안내해드리겠습니다|설명해드리겠습니다|도와드릴게요)[.!]?\\s*")
    private val roleplay = Regex("(?m)^\\s*\\*[^*\\n]{2,40}\\*\\s*$")
    private val aiSelf = Regex("(?i)(AI\\s*로서|인공지능\\s*언어\\s*모델로서|저는\\s*AI입니다)")

    fun apply(text: String): String {
        var t = text.trim()
        t = prefix.replace(t, "")
        t = t.lines().filterNot { roleplay.matches(it) }.joinToString("\n")
        t = aiSelf.replace(t, "")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }

    fun isConsistent(text: String): Boolean = text == apply(text)
}

/** #102 — 실패 패턴 자동 학습 노트 (CodingLessons) */
object CodingLessons {
    data class Lesson(val failure: String, val rule: String, val count: Int = 1)
    private val list = mutableListOf<Lesson>()
    const val MAX = 24

    @Synchronized
    fun add(failure: String, rule: String): Lesson? {
        val f = failure.trim().take(120); val r = rule.trim().take(200)
        if (f.isBlank() || r.isBlank()) return null
        val idx = list.indexOfFirst { it.failure.equals(f, true) }
        if (idx >= 0) { list[idx] = list[idx].copy(count = list[idx].count + 1); return list[idx] }
        val l = Lesson(f, r)
        list.add(l)
        while (list.size > MAX) list.removeAt(0)
        return l
    }

    fun fromError(error: String): Lesson? {
        val e = error.trim(); if (e.isBlank()) return null
        val rule = when {
            Regex("is not defined|Uncaught ReferenceError", RegexOption.IGNORE_CASE).containsMatchIn(e) -> "함수·변수 이름을 쓰기 전에 선언했는지 확인하고, 3D 스폰은 groundHeight 계산 뒤 +2 높이에서 시작하라."
            Regex("NullPointerException", RegexOption.IGNORE_CASE).containsMatchIn(e) -> "nullable 값은 사용 전에 ?. 와 사전 검사를 넣어라."
            Regex("IndexOutOfBounds", RegexOption.IGNORE_CASE).containsMatchIn(e) -> "배열 접근 전 indices 범위 검사를 넣어라."
            Regex("WebGL|getError|context lost", RegexOption.IGNORE_CASE).containsMatchIn(e) -> "WebGL 컨텍스트 생성 실패 시 2D 캔버스 폴백을 준비하라."
            else -> "실패 로그의 최초 원인 줄을 먼저 고친 뒤 재실행하라."
        }
        return add(e.lines().firstOrNull { it.isNotBlank() } ?: e, rule)
    }

    fun all(): List<Lesson> = synchronized(list) { list.toList() }
    fun clear() = synchronized(list) { list.clear() }
    fun promptBlock(): String = if (all().isEmpty()) "" else "# 이전 실패 교훈\n" + all().joinToString("\n") { "- ${it.failure} → ${it.rule}" }
}

/** #57 · #58 — 대용량 문서 청크 분할 병렬 요약 & 일괄 변환 파이프라인 */
object BatchPipeline {

    /** 문단/문장 경계를 지키며 [maxChars] 이하 청크로 나눈다 */
    fun chunkText(text: String, maxChars: Int = 2_000): List<String> {
        val t = text.replace("\r\n", "\n").trim()
        if (t.isEmpty()) return emptyList()
        if (t.length <= maxChars) return listOf(t)
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        val pieces = t.split(Regex("(?<=\\n)|(?<=[.!?。])\\s+"))
        for (p in pieces) {
            if (sb.isNotEmpty() && sb.length + p.length > maxChars) { out += sb.toString().trim(); sb.clear() }
            if (p.length > maxChars) {
                // 한 덩어리가 너무 길면 글자 수 기준으로 강제 분할
                var rest = p
                while (rest.length > maxChars) { out += rest.take(maxChars); rest = rest.drop(maxChars) }
                sb.append(rest)
            } else sb.append(p)
        }
        if (sb.isNotBlank()) out += sb.toString().trim()
        return out.filter { it.isNotBlank() }
    }

    /** 청크를 병렬로 요약하고 취합 */
    suspend fun summarizeInParallel(text: String, maxChars: Int = 2_000, workers: Int = 4, summarize: suspend (String) -> String): String {
        val chunks = chunkText(text, maxChars)
        val tasks = chunks.mapIndexed { i, c -> ParallelWorkerPool.WorkerTask("chunk_$i", "청크 ${i + 1}/${chunks.size}", { summarize(c) }) }
        val results = ParallelWorkerPool.run(tasks, workers)
        return results.mapIndexedNotNull { i, r -> if (r.ok) "(${i + 1}) ${r.output.trim()}" else null }.joinToString("\n")
    }

    /** 여러 항목을 batchSize 단위로 나눠 병렬 처리 */
    suspend fun <T, R> batch(items: List<T>, batchSize: Int = 8, transform: suspend (List<T>) -> List<R>): List<R> {
        if (items.isEmpty()) return emptyList()
        val groups = items.chunked(batchSize.coerceAtLeast(1))
        val parts = coroutineScope { groups.map { g -> async(Dispatchers.IO) { transform(g) } }.awaitAll() }
        return parts.flatten()
    }
}
