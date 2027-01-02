package com.nexus.agent.agent

/**
 * 1.0.85 — 화면 조작 루프 가드 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보: "계획은 잘세우는데 클릭이 안돼" — 캡처에서 `[159] "…추가 작업입니다"` 클릭 →
 *  `[0] "시트 닫기"` 클릭을 4번 연속 A→B→A→B 로 무한 반복했다. 또 없는 번호(예: [1000])를 찍거나
 *  "추가" 키워드 오인으로 엉뚱한 버튼을 눌렀다 되돌아왔다.
 *
 *  - 직전에 눌렀다 닫고 돌아온 요소(A → 닫기/뒤로 → A)나 최근 2회 이상 누른 동일 요소는 다시 선택하지 못하게 차단한다.
 *  - 모델 프롬프트에 "방금 눌러봤으나 목적과 달랐던 항목(재클릭 금지)" 목록으로 명시한다.
 *  - 존재하지 않는 번호를 찍었거나 차단이 걸렸으면 다음 스텝에서 Vision 스크린샷을 첨부하도록 표시한다.
 */
object LoopGuard {
    /** 화면 요소 최대 개수 (ScreenReader.MAX_ELEMENTS · ScreenSnapshotFormatter.MAX_NODES 와 동일 · 1.0.126 160 → 200) */
    const val MAX_ELEMENTS = 200
    const val MAX_HISTORY = 12
    /** 최근 이 횟수 이상 누른 동일 요소는 다시 선택하지 못하게 차단 */
    const val BLOCK_AFTER_COUNT = 2

    enum class Kind { CLICK, DISMISS, OTHER }

    data class Entry(val sig: String, val label: String, val kind: Kind, val step: Int)

    /** 닫기·뒤로·취소 버튼으로 보는 라벨 조각 */
    val DISMISS_WORDS = listOf("닫기", "닫", "취소", "뒤로", "나가기", "내리기", "close", "back", "dismiss", "×", "✕", "✖")

    fun optId(action: AgentAction): Int? {
        val raw = action.args.opt("id") ?: action.args.opt("index") ?: return null
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toDoubleOrNull()?.toInt()
            else -> null
        }
    }

    /**
     * 1.0.126 — 화면 요소 범위를 벗어난 번호인가.
     *  [maxIndex] 는 `snap.maxElementIndex()` (접근성 요소 + OCR 항목을 포함한 **실제 최대 표시 번호**)를 넘긴다.
     *  예전에는 elements.size(구멍 있는 목록 길이)를 넘겨 OCR 항목이 있는 화면에서 뒷번호가 범위 초과로 오판됐다.
     *  (maxIndex 가 0 이면 아직 스냅샷이 없다는 뜻이라 MAX_ELEMENTS 상한만 본다)
     */
    fun isInvalidId(id: Int?, maxIndex: Int): Boolean {
        if (id == null) return false
        if (id < 0) return true
        if (maxIndex <= 0) return id > MAX_ELEMENTS
        return id < 1 || id > maxIndex
    }

    /** 클릭 계열 행동의 대상 라벨 (text/label/hint/target) */
    fun displayLabel(action: AgentAction): String {
        val label = action.args.optString("text", "").ifBlank { action.args.optString("label", "") }
            .ifBlank { action.args.optString("hint", "") }.ifBlank { action.args.optString("target", "") }
            .trim()
        if (label.isNotEmpty()) return label.take(30)
        val id = optId(action)
        if (id != null) return "[$id]"
        if (action.name == "tap") return "(${action.args.optInt("x", 500)},${action.args.optInt("y", 500)})"
        return action.name
    }

    /** 클릭 계열 행동의 대상 서명. 클릭·길게 누르기·좌표 탭이 아니면 null */
    fun clickSignature(action: AgentAction): String? = when (action.name) {
        "click", "long_click" -> {
            val label = displayLabel(action).lowercase().replace(Regex("\\s+"), " ")
            val id = optId(action)
            when {
                !label.startsWith("[") && label.isNotEmpty() -> "label:$label"
                id != null -> "id:$id"
                else -> "click:" + action.args.toString().take(60)
            }
        }
        "tap" -> "tap:${action.args.optInt("x", 500) / 25}:${action.args.optInt("y", 500) / 25}"
        else -> null
    }

    /** 닫기·뒤로 계열 버튼인가 */
    fun kindOfLabel(label: String): Kind {
        val t = label.lowercase().replace(" ", "")
        if (t.isEmpty()) return Kind.CLICK
        return if (DISMISS_WORDS.any { t == it || t.contains(it) }) Kind.DISMISS else Kind.CLICK
    }

    /** 한 작업(run) 동안의 클릭 기록 */
    class History {
        private val entries = ArrayDeque<Entry>()
        private val failedLabels = LinkedHashSet<String>()

        /**
         * 1.0.116 — 사용자 설정 `ignoreToolLoopGuard` 가 켜지면 재클릭·왕복 차단도 건너뛴다
         * (화면 조작이 중간에 멈춰 버리지 않게). 기록은 그대로 남긴다.
         */
        var ignoreGuard: Boolean = false

        fun entries(): List<Entry> = entries.toList()

        fun record(sig: String, label: String, step: Int) {
            val clean = label.trim().take(30).ifBlank { sig }
            entries.addLast(Entry(sig, clean, kindOfLabel(clean), step))
            while (entries.size > MAX_HISTORY) entries.removeFirst()
        }

        /** 이 요소를 다시 누르면 차단해야 하는가 */
        fun isBlocked(sig: String): Boolean {
            // 1.0.116 — 반복 차단 무시 설정이면 재클릭 차단을 건너뛴다
            if (ignoreGuard) return false
            // 1) 최근 2회 이상 누른 동일 요소 → 다음 스텝에서 다시 선택하지 못하게 차단
            if (entries.count { it.sig == sig } >= BLOCK_AFTER_COUNT) return true
            // 2) 직전에 눌렀다 닫고 돌아온 요소: [같은 요소 → 닫기/뒤로] 직후 같은 요소를 또 누르려 하면 차단 (A→B→A 왕복)
            val last = entries.lastOrNull() ?: return false
            if (last.kind == Kind.DISMISS && entries.size >= 2) {
                val before = entries[entries.size - 2]
                if (before.sig == sig) return true
            }
            return false
        }

        /** 이 클릭이 A→B→A 왕복(닫고 돌아온 요소)인가 — 차단 + Vision 폴백 대상 */
        fun isOscillation(sig: String): Boolean {
            val last = entries.lastOrNull() ?: return false
            if (last.kind != Kind.DISMISS || entries.size < 2) return false
            return entries[entries.size - 2].sig == sig
        }

        fun recordFailure(label: String) {
            val clean = label.trim().take(30)
            if (clean.isNotEmpty()) failedLabels.add(clean)
        }

        /** 모델 프롬프트에 넣는 "재클릭 금지" 블록 (반복·왕복·실패 항목) */
        fun promptBlock(): String {
            if (ignoreGuard) return ""
            val banned = LinkedHashSet<String>()
            entries.forEach { e -> if (isBlocked(e.sig)) banned.add(e.label) }
            val last = entries.lastOrNull()
            if (last != null && last.kind == Kind.DISMISS && entries.size >= 2) {
                banned.add(entries[entries.size - 2].label)
                banned.add(last.label)
            }
            banned.addAll(failedLabels)
            if (banned.isEmpty()) return ""
            return "\n\n# 재클릭 금지 (방금 눌러봤으나 목적과 달랐던 항목)\n" +
                "- " + banned.joinToString(", ") { "\"$it\"" } +
                " — 이 항목들은 다시 누르지 마라. 같은 자리를 되풀이하지 말고 다른 요소·스크롤·뒤로 가기, " +
                "또는 첨부한 화면 스크린샷에서 실제 버튼(+, ⋮, 아이콘)의 위치를 찾아 tap{\"x\",\"y\"}(0~1000 비율)로 눌러라."
        }

        fun blockedBanner(label: String): String =
            "재클릭 금지: \"$label\" 은(는) 방금 눌러봤으나 목적과 달랐거나 같은 요소를 반복 중이라 다시 누르지 않았다. " +
                "다른 요소·스크롤·뒤로 가기, 또는 화면 스크린샷에서 실제 버튼 위치를 찾아 tap(x,y)로 누르라."
    }
}
