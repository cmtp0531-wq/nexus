package com.nexus.agent.agent

/**
 * 1.0.76 — 스킬 실행기: 스킬 ID 로 실제 연산·포매터·템플릿을 바로 돌리거나(결정적 스킬),
 * 모델용 실행 프롬프트 + 품질 루브릭을 만든다(생성형 스킬). 1.0.80 — 216개 전부 [execute] 로 도달 가능하다.
 */
object SkillRuntime {

    data class Execution(
        val skill: SkillSpec,
        /** 모델에 넘기는 최종 프롬프트 (실행 지침 + 예시 + 사용자 입력) */
        val prompt: String,
        /** 모델 없이 앱에서 바로 계산된 결과 (결정적 스킬만) */
        val direct: String?,
        val rubric: List<QualityGate.Criterion>,
        val tools: List<String>,
    ) {
        val deterministic: Boolean get() = direct != null
    }

    /** 모듈 템플릿으로 바로 실행되는 스킬 ID → CodingModules 모듈 ID */
    val MODULE_SKILLS: Map<String, String> = mapOf(
        "three_video_render" to "three_video", "verlet_cloth" to "verlet_cloth", "physics_engine" to "physics",
        "fluid_particles" to "particles", "orbit_sim" to "orbit", "wave_optics" to "wave", "molecule_viewer" to "molecule",
        "terrain_gen" to "terrain", "character_anim" to "character", "audio_visualizer" to "audio_visualizer",
        "camera_shader" to "shader_post", "fractal_shader" to "fractal", "web_audio_synth" to "audio_synth",
        "image_crop" to "image_editor", "html_slides" to "slides", "pomodoro" to "pomodoro", "habit_tracker" to "habit_tracker",
        "sprite_sheet" to "sprite_sheet",
    )

    /** 모델 없이 앱에서 바로 계산할 수 있는 스킬 (결정적 핸들러) */
    val DIRECT_SKILLS: Set<String> = setOf(
        "regex_tester", "json_formatter", "sql_builder", "curl_tester", "git_review", "big_o_analyzer", "css_layout",
        "a11y_check", "html_bundler", "unit_test_gen", "stacktrace_diagnose", "color_palette", "char_counter",
        "ai_tone_fix", "split_math", "password_check", "clipboard_cleaner", "text_diff", "unit_convert",
        "chem_balance", "equation_verifier", "mistake_analysis", "vocab_root_card", "syntax_analysis",
        "speech_timer", "qr_generator", "srt_generator", "waveform_card", "favicon_gen", "logo_banner",
        "md_to_print", "feedback_rule", "tts_breath", "dday_planner", "colorblind_sim", "skill_catalog_ui",
    ) + MODULE_SKILLS.keys + SkillExtras.skills.map { it.id }

    private fun splitPair(input: String): Pair<String, String> {
        val parts = input.split("|||", limit = 2)
        return if (parts.size == 2) parts[0] to parts[1] else parts[0] to ""
    }

    /** 결정적 스킬의 실제 실행. 해당 스킬이 아니면 null */
    fun runDirect(skillId: String, input: String): String? {
        MODULE_SKILLS[skillId]?.let { mid -> return CodingModules.byId(mid)?.source }
        // 1.0.80 — 신규 106개 실동작 스킬 (번호 111..216 · 16개 영역)
        SkillExtras.run(skillId, input)?.let { return it }
        return when (skillId) {
            "regex_tester" -> {
                val (pattern, text) = splitPair(input)
                val p = pattern.trim().ifBlank { input.trim() }
                val t = if (text.isNotBlank()) text else input.removePrefix(pattern)
                val hits = CodingModules.regexMatches(p, t)
                CodingModules.explainRegex(p).joinToString("\n") { "· $it" } + "\n\n매칭 ${hits.size}개: " + hits.take(10).joinToString(", ") { it.text }
            }
            "json_formatter" -> {
                val fixed = CodingModules.prettyJson(input) ?: CodingModules.prettyJson(CodingModules.repairJson(input))
                fixed ?: "JSON 문법 오류가 있습니다. 복구 시도본:\n" + CodingModules.repairJson(input)
            }
            "sql_builder" -> {
                val sql = if (input.trim().uppercase().startsWith("SELECT")) input.trim() else CodingModules.buildSql(input.trim().ifBlank { "table_name" })
                val risks = CodingModules.sqlRisk(sql)
                sql + "\n\n인젝션 점검: " + (if (risks.isEmpty()) "위험 없음" else risks.joinToString("; "))
            }
            "curl_tester" -> CodingModules.curlToFetch(input)
            "git_review", "text_diff" -> {
                val (a, b) = splitPair(input)
                val d = CodingModules.diffLines(a, b)
                val add = d.count { it.kind == CodingModules.DiffKind.ADD }; val del = d.count { it.kind == CodingModules.DiffKind.DEL }
                d.joinToString("\n") { when (it.kind) {
                    CodingModules.DiffKind.ADD -> "+ " + it.text
                    CodingModules.DiffKind.DEL -> "- " + it.text
                    CodingModules.DiffKind.SAME -> "  " + it.text
                } } + "\n\n요약: +$add 줄, -$del 줄"
            }
            "big_o_analyzer" -> CodingModules.bigOHint(input)
            "css_layout" -> CodingModules.cssLayout(input.trim().ifBlank { "center" })
            "a11y_check" -> CodingModules.a11yCheck(input).let { if (it.isEmpty()) "접근성 문제를 찾지 못했습니다." else it.joinToString("\n") { "· $it" } }
            "html_bundler" -> CodingModules.bundleHtml("NOX", "", input, "")
            "unit_test_gen" -> CodingModules.testCases(input.trim().ifBlank { "targetFunction" }, listOf("0", "1", "-1", "100"))
            "stacktrace_diagnose" -> CodingModules.diagnoseStack(input)?.let { "원인: ${it.exception} — ${it.message}\n위치: ${it.location}\n해결: ${it.hint}" } ?: "스택트레이스에서 원인을 찾지 못했습니다."
            "color_palette" -> CodingModules.paletteFrom(input.trim().ifBlank { "#22d3ee" }).entries.joinToString("\n") { "--${it.key}: ${it.value}" }
            "char_counter" -> CodingModules.textMetrics(input).entries.joinToString("\n") { "${it.key}: ${it.value}" }
            "ai_tone_fix" -> CodingModules.aiToneHits(input).let { if (it.isEmpty()) "AI 번역투·상투어가 감지되지 않았습니다." else it.joinToString("\n") { "· $it" } }
            "split_math" -> {
                val nums = Regex("\\d+(?:\\.\\d+)?").findAll(input).map { it.value.toDoubleOrNull() ?: 0.0 }.toList()
                val total = nums.getOrElse(0) { 0.0 }.toLong(); val people = nums.getOrElse(1) { 1.0 }.toInt().coerceAtLeast(1)
                val (each, rem) = CodingModules.splitBill(total, people)
                "더치페이: 1인 ${each}원, 나머지 ${rem}원"
            }
            "password_check" -> {
                if (input.isBlank()) "생성: " + CodingModules.generatePassword(16)
                else CodingModules.passwordStrength(input).let { st ->
                    "${st.score}점 ${st.label} · 엔트로피 ${"%.1f".format(st.entropyBits)}bit\n" +
                        if (st.issues.isEmpty()) "문제 없음" else st.issues.joinToString("\n") { "· $it" }
                }
            }
            "clipboard_cleaner" -> CodingModules.cleanClipboard(input)
            "unit_convert" -> {
                val parts = input.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
                val v = parts.getOrNull(0)?.toDoubleOrNull()
                val f = parts.getOrNull(1).orEmpty(); val t = parts.getOrNull(2).orEmpty()
                if (v != null && f.isNotBlank() && t.isNotBlank()) CodingModules.unitConvert(v, f, t)?.let { "$v $f = ${"%.4f".format(it).trimEnd('0').trimEnd('.')} $t" } ?: "변환할 수 없는 단위입니다 ($f → $t)"
                else "입력 예: 10 km mi"
            }
            "chem_balance" -> {
                if (input.contains("=") || input.contains("->") || input.contains("→")) CodingModules.balanceEquation(input) ?: "계수를 맞출 수 없는 반응식입니다."
                else CodingModules.molarMass(input.trim())?.let { "$input 분자량 = ${"%.3f".format(it)} g/mol" } ?: "분자식을 해석할 수 없습니다."
            }
            "equation_verifier" -> {
                val (a, b) = splitPair(input)
                if (a.isBlank() || b.isBlank()) "두 식을 '첫 식|||다음 식' 형식으로 입력하세요."
                else if (CodingModules.equationsEquivalent(a, b)) "두 식은 동치입니다 ✅" else "두 식은 동치가 아닙니다 ❌ (변형 단계를 확인하세요)"
            }
            "mistake_analysis" -> {
                val (a, b) = splitPair(input)
                CodingModules.mistakeType(a, b)
            }
            "vocab_root_card" -> CodingModules.vocabCard(input.trim())
            "syntax_analysis" -> CodingModules.syntaxRoles(input).joinToString("\n")
            "speech_timer" -> CodingModules.speechLength(input)
            "qr_generator" -> CodingModules.qrSvg(input.trim().ifBlank { "https://cmtp0531-wq.github.io/nexus/" }) .ifBlank { "QR로 만들 수 없는 입력입니다 (106바이트 이하)" }
            "srt_generator" -> CodingModules.buildSrt(input)
            "waveform_card" -> CodingModules.waveformSvg(emptyList())
            "favicon_gen" -> CodingModules.faviconSvg(input.trim().ifBlank { "N" })
            "logo_banner" -> { val (t, s) = splitPair(input); CodingModules.bannerSvg(t.ifBlank { "NOX" }, s) }
            "md_to_print" -> CodingModules.markdownToPrintHtml(input)
            "feedback_rule" -> CodingModules.feedbackRule(input)
            "tts_breath" -> CodingModules.tuneTtsScript(input)
            "dday_planner" -> {
                val nums = Regex("\\d+").findAll(input).map { it.value.toLong() }.toList()
                if (nums.size >= 2) "D-${CodingModules.dday(nums[0], nums[1])}" else "오늘과 목표 날짜(epoch day) 두 수를 입력하세요."
            }
            "colorblind_sim" -> { val (hex, type) = splitPair(input); CodingModules.colorblindSim(hex.trim().ifBlank { "#22d3ee" }, type.trim().ifBlank { "deuteranopia" }) }
            "skill_catalog_ui" -> SkillRegistry.all.groupBy { it.category }.entries.joinToString("\n\n") { (c, list) ->
                "## ${c.label} (${list.size})\n" + list.joinToString("\n") { "  #${it.no} ${it.name} — ${it.summary}" }
            }
            else -> null
        }
    }

    /** 스킬 실행: 결정적이면 바로 계산하고, 아니면 실행 프롬프트를 만든다 */
    fun execute(skillId: String, input: String = ""): Execution? {
        val skill = SkillRegistry.byId[skillId] ?: return null
        val direct = runDirect(skillId, input)
        val prompt = buildString {
            appendLine("# 스킬 #${skill.no} ${skill.name}")
            appendLine(skill.instruction)
            appendLine("도구: " + skill.tools.joinToString(", "))
            appendLine("품질 기준: " + skill.rubric.joinToString(" / "))
            appendLine("예시: " + skill.example)
            if (input.isNotBlank()) { appendLine(); appendLine("사용자 입력:"); appendLine(input.trim()) }
        }.trim()
        return Execution(skill, prompt, direct, QualityGate.fromSkill(skill), skill.tools)
    }

    /** 1.0.80 — 216개 전부 execute 가능하고, 결정적 스킬은 실제 결과를 내는지 자체 점검 */
    fun selfTest(): List<String> {
        val problems = mutableListOf<String>()
        SkillRegistry.all.forEach { s ->
            val ex = execute(s.id, s.example)
            if (ex == null) problems += "#${s.no} ${s.id}: execute 실패"
            else if (ex.prompt.isBlank()) problems += "#${s.no} ${s.id}: 빈 프롬프트"
            if (s.id in DIRECT_SKILLS && ex?.direct.isNullOrBlank()) problems += "#${s.no} ${s.id}: 결정적 핸들러 결과 없음"
        }
        return problems
    }
}
