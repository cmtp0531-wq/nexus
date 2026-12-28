package com.nexus.agent

import com.nexus.agent.agent.CapabilityCombo
import com.nexus.agent.agent.CapabilityPlan
import com.nexus.agent.agent.Prompt
import com.nexus.agent.data.OfflineTtsStore
import com.nexus.agent.data.Settings
import com.nexus.agent.voice.OfflineNeuralTts
import com.nexus.agent.voice.SystemVoiceFilter
import com.nexus.agent.voice.SystemVoiceInfo
import com.nexus.agent.voice.SystemVoiceTuning
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * NOX 1.0.42 —
 * ① 다운로드형 오프라인 한국어 신경망 TTS (Sherpa-ONNX v2.0.4 + Supertonic-3 남/여 10인)
 * ② 기기 기본 TextToSpeech 오프라인 음성 필터 · 삼성/구글 코드명 성별 힌트 · 시스템 음성 설치 버튼
 * ③ `+` 시트 능력 중복(멀티) 선택 (학습·글쓰기·코딩·검색/심층리서치·깊게 생각하기 독립 토글 + 조합 실행)
 * ④ UI 클릭 반응성 · 렉 최소화 (bouncyClick 정비 · NexusTheme remember/SideEffect · 메인 스레드 I/O 제거)
 * ⑤ 펼침/접힘 화살표 방향 (접힘 ▼ / 펼침 ▲)
 * ⑥ 버전 42
 */
class Version142Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()

    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun themeSrc() = src("src/main/java/com/nexus/agent/ui/Theme.kt")
    private fun gradleSrc() = src("build.gradle.kts")

    // ─────────── 1. 오프라인 한국어 신경망 TTS (Sherpa-ONNX + Supertonic-3) ───────────

    @Test fun offlineTtsModelFilesAndConstants() {
        // 필수 7파일 — Supertonic-3 압축(128MB) 안의 실제 파일 이름과 일치
        assertEquals(7, OfflineTtsStore.REQUIRED_FILES.size)
        assertEquals(
            listOf(
                "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx",
                "vocoder.int8.onnx", "tts.json", "unicode_indexer.bin", "voice.bin",
            ),
            OfflineTtsStore.REQUIRED_FILES,
        )
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
            OfflineTtsStore.MODEL_URL,
        )
        assertEquals(128_774_318L, OfflineTtsStore.EXPECTED_BYTES)
        assertEquals("offline_tts/supertonic-3", OfflineTtsStore.DIR_NAME)
        assertEquals(10, OfflineTtsStore.SPEAKER_COUNT)
        // 화자 라벨: sid 0~4 = 여성 1~5(F1~F5), sid 5~9 = 남성 1~5(M1~M5)
        assertEquals("여성 1", OfflineTtsStore.speakerLabel(0))
        assertEquals("여성 5", OfflineTtsStore.speakerLabel(4))
        assertEquals("남성 1", OfflineTtsStore.speakerLabel(5))
        assertEquals("남성 5", OfflineTtsStore.speakerLabel(9))
        assertEquals("남성 5", OfflineTtsStore.speakerLabel(99))

        // 필수 파일 누락 검사 (빈 폴더 → 7개 모두 누락, 하나씩 채우면 줄어든다)
        val dir = File.createTempFile("nox_tts_", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            assertEquals(7, OfflineTtsStore.missingRequiredFiles(dir).size)
            assertFalse(OfflineTtsStore.hasRequiredFiles(dir))
            OfflineTtsStore.REQUIRED_FILES.forEach { name -> File(dir, name).writeBytes(byteArrayOf(1, 2, 3)) }
            assertTrue(OfflineTtsStore.hasRequiredFiles(dir))
            assertEquals(emptyList<String>(), OfflineTtsStore.missingRequiredFiles(dir))
            // 0바이트 파일은 없는 것으로 본다
            File(dir, "voice.bin").writeBytes(ByteArray(0))
            assertEquals(listOf("voice.bin"), OfflineTtsStore.missingRequiredFiles(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun offlineTtsArchiveExtractionKeepsOnlyRequiredFiles() {
        // tar.bz2 안에 폴더 구조 + 불필요한 파일이 섞여 있어도 필수 7파일만 꺼낸다
        val tmp = File.createTempFile("nox_tts_archive_", ".tar.bz2")
        val out = File.createTempFile("nox_tts_out_", "").let { f -> f.delete(); f.mkdirs(); f }
        val stage = File.createTempFile("nox_tts_stage_", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            val root = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
            BZip2CompressorOutputStream(FileOutputStream(tmp)).use { bz ->
                TarArchiveOutputStream(bz).use { tar ->
                    fun put(name: String, data: ByteArray) {
                        val e = TarArchiveEntry(name)
                        e.size = data.size.toLong()
                        tar.putArchiveEntry(e)
                        tar.write(data)
                        tar.closeArchiveEntry()
                    }
                    OfflineTtsStore.REQUIRED_FILES.forEachIndexed { i, n -> put("$root/$n", ByteArray(16 + i) { i.toByte() }) }
                    put("$root/README.md", "ignored".toByteArray())
                    put("$root/LICENSE", "ignored".toByteArray())
                    put("../evil.bin", "nope".toByteArray())
                }
            }
            OfflineTtsStore.extractRequired(tmp, out, stage)
            assertTrue(OfflineTtsStore.hasRequiredFiles(out))
            assertFalse("목록에 없는 README 는 꺼내지 않는다", File(out, "README.md").exists())
            assertFalse("경로 순회 파일도 꺼내지 않는다", File(out.parentFile, "evil.bin").exists())
            assertEquals("원본 크기 유지", 16L + 2, File(out, "vector_estimator.int8.onnx").length())
        } finally {
            tmp.delete()
            out.deleteRecursively()
            stage.deleteRecursively()
        }
    }

    @Test fun offlineNeuralTtsWavEncodingAndEngineConfig() {
        // 16-bit PCM mono WAV 헤더·샘플 인코딩 (순수 Kotlin)
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 1f, -1f)
        val sr = 22050
        val wav = OfflineNeuralTts.toWav(samples, sr)
        assertEquals(44 + samples.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + samples.size * 2, bb.getInt(4))
        assertEquals(1, bb.getShort(20).toInt())
        assertEquals(1, bb.getShort(22).toInt())
        assertEquals(sr, bb.getInt(24))
        assertEquals(16, bb.getShort(34).toInt())
        assertEquals(samples.size * 2, bb.getInt(40))
        assertEquals(0, bb.getShort(44).toInt())
        assertEquals((0.5f * 32767f).toInt(), bb.getShort(46).toInt())
        assertEquals((-0.5f * 32767f).toInt(), bb.getShort(48).toInt())
        assertEquals(32767, bb.getShort(50).toInt())
        assertEquals(-32767, bb.getShort(52).toInt())
        assertEquals(4, OfflineNeuralTts.NUM_STEPS) // 1.0.88 — 8 → 4 (추론 속도 2배)
        assertEquals(4, OfflineNeuralTts.MAX_THREADS)
        assertEquals("ko", OfflineNeuralTts.LANG_KO)
        // 1.0.88 — CPU 개수에 맞춘 스레드 수(최소 2 · 최대 4)
        assertEquals(2, OfflineNeuralTts.threadCount(1))
        assertEquals(2, OfflineNeuralTts.threadCount(2))
        assertEquals(3, OfflineNeuralTts.threadCount(3))
        assertEquals(4, OfflineNeuralTts.threadCount(4))
        assertEquals(4, OfflineNeuralTts.threadCount(16))
        // 1.0.88 — 16-bit PCM 메모리 변환 (AudioTrack 직접 재생용)
        val pcm16 = OfflineNeuralTts.toPcm16(floatArrayOf(0f, 0.5f, -0.5f, 1f))
        assertEquals(8, pcm16.size)
        assertEquals(0, pcm16[0].toInt()); assertEquals(0, pcm16[1].toInt())
        assertEquals((0.5f * 32767f).toInt() and 0xFF, pcm16[2].toInt() and 0xFF)
        val pcmShorts = OfflineNeuralTts.toPcmShorts(floatArrayOf(0f, 0.5f, -0.5f, 1f))
        assertEquals(4, pcmShorts.size)
        assertEquals((0.5f * 32767f).toInt().toShort(), pcmShorts[1])
        assertEquals((-0.5f * 32767f).toInt().toShort(), pcmShorts[2])

        // Sherpa-ONNX Supertonic-3 OfflineTts 설정 — 7파일 절대 경로 · CPU · 2~4스레드(1.0.88)
        val dir = File("/tmp/nox_tts_cfg")
        val cfg = OfflineNeuralTts.buildConfig(dir)
        val sup = cfg.model.supertonic
        assertTrue(sup.durationPredictor.endsWith("duration_predictor.int8.onnx"))
        assertTrue(sup.textEncoder.endsWith("text_encoder.int8.onnx"))
        assertTrue(sup.vectorEstimator.endsWith("vector_estimator.int8.onnx"))
        assertTrue(sup.vocoder.endsWith("vocoder.int8.onnx"))
        assertTrue(sup.ttsJson.endsWith("tts.json"))
        assertTrue(sup.unicodeIndexer.endsWith("unicode_indexer.bin"))
        assertTrue(sup.voiceStyle.endsWith("voice.bin"))
        assertTrue(File(sup.voiceStyle).isAbsolute)
        assertTrue(cfg.model.numThreads in 2..4)
        assertEquals(OfflineNeuralTts.threadCount(), cfg.model.numThreads)
        assertEquals(4, OfflineNeuralTts.buildConfig(dir, threads = 99).model.numThreads)
        assertEquals("cpu", cfg.model.provider)
        assertFalse(cfg.model.debug)
    }

    @Test fun offlineTtsSourcesWired() {
        // 의존성: Sherpa-ONNX Android AAR(GitHub Release v2.0.4) + commons-compress 1.27.1
        val g = gradleSrc()
        assertTrue(g.contains("sherpa-onnx-2.0.4.aar"))
        assertTrue(g.contains("downloadSherpaOnnxAar"))
        assertTrue(g.contains("org.apache.commons:commons-compress:1.27.1"))
        assertTrue(g.contains("implementation(files(sherpaOnnxAar)"))

        val store = src("src/main/java/com/nexus/agent/data/OfflineTtsStore.kt")
        assertTrue(store.contains("class OfflineTtsStore"))
        assertTrue(store.contains("BZip2CompressorInputStream"))
        assertTrue(store.contains("TarArchiveInputStream"))
        assertTrue(store.contains("fun isInstalled(): Boolean"))
        assertTrue(store.contains("suspend fun download(settings: Settings? = null): Boolean"))
        assertTrue(store.contains("STATUS_EXTRACTING"))
        assertTrue(store.contains("settings?.offlineNeuralTts = true"))
        assertTrue(store.contains("fun cancelDownload()"))
        assertTrue(store.contains("PART_SUFFIX"))

        val neural = src("src/main/java/com/nexus/agent/voice/OfflineNeuralTts.kt")
        assertTrue(neural.contains("import com.k2fsa.sherpa.onnx.OfflineTts"))
        assertTrue(neural.contains("import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig"))
        assertTrue(neural.contains("import com.k2fsa.sherpa.onnx.GenerationConfig"))
        assertTrue(neural.contains("generateWithConfig("))
        assertTrue(neural.contains("extra = mapOf(\"lang\" to LANG_KO)"))
        assertTrue(neural.contains("numSteps = NUM_STEPS"))
        assertTrue(neural.contains("sid = sid"))

        // Settings
        val st = settingsSrc()
        assertTrue(st.contains("var offlineNeuralTts: Boolean"))
        assertTrue(st.contains("putBoolean(\"offline_neural_tts\""))
        assertTrue(st.contains("var offlineSpeakerId: Int"))
        assertTrue(st.contains("putInt(\"offline_speaker_id\""))
        assertEquals(0, Settings.clampOfflineSpeaker(-5))
        assertEquals(9, Settings.clampOfflineSpeaker(100))
        assertEquals(7, Settings.clampOfflineSpeaker(7))
        assertEquals(0, Settings.OFFLINE_SPEAKER_DEFAULT)

        // NexusApp 에 저장소 등록
        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("lateinit var offlineTts: OfflineTtsStore"))
        assertTrue(app.contains("offlineTts = OfflineTtsStore(this)"))

        // Speaker 통합: 기기 TTS 보다 오프라인 신경망 TTS 우선 + 실패 시 기기 TTS 폴백
        val sp = speakerSrc()
        assertTrue(sp.contains("app.settings.offlineNeuralTts && app.offlineTts.isInstalled()"))
        assertTrue(sp.contains("speakNeuralChunks(clean, onDone)"))
        assertTrue(sp.contains("private fun speakNeuralChunks("))
        assertTrue(sp.contains("private fun speakDeviceChunks("))
        assertTrue(sp.contains("OfflineNeuralTts.toPcmShorts(audio.samples)"))
        assertTrue(sp.contains("playPcmShorts("))
        assertTrue(sp.contains("neural.synthesize(piece, speakerId, speed)"))

        // 설정 화면 카드
        val o = otherSrc()
        assertTrue(o.contains("오프라인 한국어 신경망 TTS (Supertonic-3 · 남/여 10인)"))
        assertTrue(o.contains("OfflineTtsStore.SPEAKER_COUNT"))
        assertTrue(o.contains("OfflineTtsStore.speakerLabel(sid)"))
        assertTrue(o.contains("app.offlineTts.download(s)"))
        assertTrue(o.contains("app.offlineTts.cancelDownload()"))
        assertTrue(o.contains("app.offlineTts.delete(s)"))
        assertTrue(o.contains("app.speaker.releaseNeuralTts()"))
    }

    // ─────────── 2. 기기 기본 TTS 오프라인 필터 · 코드명 성별 힌트 ───────────

    @Test fun systemVoiceOfflineFilterAndKoreanCodeNames() {
        // 삼성/구글 한국어 TTS 코드명 힌트
        assertEquals(SystemVoiceTuning.MALE, SystemVoiceTuning.genderOf("ko-KR-SMTm00"))
        assertEquals(SystemVoiceTuning.MALE, SystemVoiceTuning.genderOf("ko-kr-x-ism"))
        assertEquals(SystemVoiceTuning.MALE, SystemVoiceTuning.genderOf("ko-KR-koc-local"))
        assertEquals(SystemVoiceTuning.FEMALE, SystemVoiceTuning.genderOf("ko-KR-SMTf00"))
        assertEquals(SystemVoiceTuning.FEMALE, SystemVoiceTuning.genderOf("ko-kr-x-kof"))
        assertEquals(SystemVoiceTuning.FEMALE, SystemVoiceTuning.genderOf("ko-KR-kod-local"))
        assertEquals("", SystemVoiceTuning.genderOf("ko-kr-x-abc"))
        // 실제 음성 이름으로 남/여 톤을 고른다
        val koVoices = listOf("ko-KR-SMTm00", "ko-KR-SMTf00")
        assertEquals("ko-KR-SMTm00", SystemVoiceTuning.resolve(SystemVoiceTuning.MALE, koVoices).voiceName)
        assertEquals("ko-KR-SMTf00", SystemVoiceTuning.resolve(SystemVoiceTuning.FEMALE, koVoices).voiceName)

        // 오프라인 필터: 인터넷이 필요한 한국어 음성은 선택 후보에서 빠지고 꼬리표만 붙는다
        val infos = listOf(
            SystemVoiceInfo("ko-KR-SMTm00", "ko", false),
            SystemVoiceInfo("ko-KR-x-online", "ko", true),
            SystemVoiceInfo("en-us-x-side", "en", false),
            SystemVoiceInfo("ko-KR-SMTf00", "ko", false),
            SystemVoiceInfo("", "ko", false),
        )
        assertEquals(listOf("ko-KR-SMTf00", "ko-KR-SMTm00"), SystemVoiceFilter.offlineKorean(infos))
        assertEquals(listOf("ko-KR-x-online" + SystemVoiceFilter.ONLINE_SUFFIX), SystemVoiceFilter.onlineOnlyLabels(infos))
        assertTrue(SystemVoiceFilter.isKorean("ko"))
        assertTrue(SystemVoiceFilter.isKorean("ko-KR"))
        assertFalse(SystemVoiceFilter.isKorean("en-US"))
        assertFalse(SystemVoiceFilter.isOfflineUsable(SystemVoiceInfo("ko-KR-x-online", "ko", true)))
        assertTrue(SystemVoiceFilter.isOfflineUsable(SystemVoiceInfo("ko-KR-SMTf00", "ko", false)))

        // 소스 불변식: scanSystemVoices 가 오프라인 지원만 남기고, 인터넷 필요 음성은 별도 목록으로
        val sp = speakerSrc()
        assertTrue(sp.contains("object SystemVoiceFilter"))
        assertTrue(sp.contains("data class SystemVoiceInfo"))
        assertTrue(sp.contains("val onlineSystemVoices: StateFlow<List<String>>"))
        assertTrue(sp.contains("SystemVoiceFilter.offlineKorean(infos)"))
        assertTrue(sp.contains("SystemVoiceFilter.onlineOnlyLabels(infos)"))
        assertTrue(sp.contains("networkRequired = v.isNetworkConnectionRequired"))
        assertTrue(sp.contains("n.contains(\"smtf\") || n.contains(\"kof\") || n.contains(\"kod\")"))
        assertTrue(sp.contains("n.contains(\"smtm\") || n.contains(\"ism\") || n.contains(\"koc\")"))

        // 설정 화면: 시스템 한국어 음성 설치 버튼 + 인터넷 필요 음성 안내
        val o = otherSrc()
        assertTrue(o.contains("TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA"))
        assertTrue(o.contains("시스템 한국어 음성 설치"))
        assertTrue(o.contains("onlineSystemVoices"))
        assertTrue(o.contains("선택 목록에서 뺐어요"))
    }

    // ─────────── 3. 능력 중복(멀티) 선택 ───────────

    @Test fun capabilitySettingsAreIndependentTogglesExceptMedia() {
        val st = settingsSrc()
        // 채팅 능력은 서로를 끄지 않는 독립 토글 (exclusiveFlag/exclusiveSearch 제거)
        assertFalse(st.contains("private fun exclusiveFlag(key: String)"))
        assertFalse(st.contains("private fun exclusiveSearch(mode: String)"))
        assertTrue(st.contains("private fun exclusiveMedia(key: String)"))
        assertFalse("이미지/동영상 외에는 다른 능력을 끄지 않는다", st.contains(".putBoolean(\"writing_mode\", key =="))
        assertFalse(st.contains(".putString(\"search_mode\", SEARCH_OFF)"))
        assertTrue(st.contains(".putBoolean(\"image_mode\", key == \"image_mode\")"))
        assertTrue(st.contains(".putBoolean(\"video_mode\", key == \"video_mode\")"))
        // 각 토글은 자기 값만 저장한다
        val codingBlock = st.substring(st.indexOf("var codingMode: Boolean"), st.indexOf("var deepThink: Boolean"))
        assertTrue(codingBlock.contains("p.edit().putBoolean(\"coding_mode\", v).apply()"))
        val writingBlock = st.substring(st.indexOf("var writingMode: Boolean"), st.indexOf("var searchMode: String"))
        assertTrue(writingBlock.contains("p.edit().putBoolean(\"writing_mode\", v).apply()"))
        val learningBlock = st.substring(st.indexOf("var learningMode: Boolean"), st.indexOf("var videoMode: Boolean"))
        assertTrue(learningBlock.contains("p.edit().putBoolean(\"learning_mode\", v).apply()"))
        val searchBlock = st.substring(st.indexOf("var searchMode: String"), st.indexOf("var imageMode: Boolean"))
        assertTrue(searchBlock.contains("p.edit().putString(\"search_mode\", cleanSearchMode(v)).apply()"))
        // 미디어끼리만 배타
        val imageBlock = st.substring(st.indexOf("var imageMode: Boolean"), st.indexOf("var learningMode: Boolean"))
        assertTrue(imageBlock.contains("if (v) exclusiveMedia(\"image_mode\")"))
        assertFalse(imageBlock.contains("exclusiveFlag"))

        // 입력창 위 활성 칩: FlowRow 안에 켜진 능력 칩이 모두 함께 표시된다
        val h = homeSrc()
        assertTrue(h.contains("FlowRow("))
        assertTrue(h.contains("private fun ActiveAbilityChip("))
        assertTrue(h.contains("if (codingMode) ActiveAbilityChip(Glyph.CODE, \"코딩 모드\")"))
        assertTrue(h.contains("if (deepThink) ActiveAbilityChip(Glyph.DEEP, \"깊게 생각하기\")"))
        assertTrue(h.contains("if (writingMode) ActiveAbilityChip(Glyph.PENCIL, \"글쓰기 켜짐\")"))
        assertTrue(h.contains("if (searchMode == \"search\") ActiveAbilityChip(Glyph.SEARCH, \"검색 켜짐\")"))
        assertTrue(h.contains("if (searchMode == \"deep\") ActiveAbilityChip(Glyph.RESEARCH, \"심층리서치 켜짐\")"))
        assertTrue(h.contains("if (learningMode) ActiveAbilityChip(Glyph.BOOK, \"학습 켜짐\""))
        assertTrue(h.contains("여러 개를 동시에 켜서 조합할 수 있어요"))
        // `+` 시트 능력 토글은 각자 독립 토글
        assertTrue(h.contains("app.settings.learningMode = !learningMode"))
        assertTrue(h.contains("app.settings.codingMode = !codingMode"))
        assertTrue(h.contains("app.settings.writingMode = !writingMode"))
        assertTrue(h.contains("app.settings.deepThink = !deepThink"))
    }

    @Test fun capabilityPlanCombinesMultipleActiveAbilities() {
        // 학습 + 검색 동시 활성화 → 주 능력 학습, 검색은 사전 근거 수집
        val learnSearch = CapabilityPlan(learning = true, search = Settings.SEARCH_QUICK)
        assertEquals("learning", learnSearch.primary())
        assertTrue(learnSearch.isCombo)
        assertEquals(1, learnSearch.comboCount())
        assertEquals(listOf("학습", "검색"), learnSearch.activeLabels())
        assertTrue(CapabilityCombo.needsEvidence(learnSearch, "learning"))
        val learnExtra = CapabilityCombo.extraSystem(learnSearch, "learning")
        assertTrue(learnExtra.contains(Prompt.webEvidenceComboBlock()))
        assertFalse("주 능력 학습 지침은 중복으로 넣지 않는다", learnExtra.contains(Prompt.learningComboBlock()))

        // 글쓰기 + 심층리서치 → 주 능력 글쓰기, 심층리서치 근거 먼저
        val writeDeep = CapabilityPlan(writing = true, search = Settings.SEARCH_DEEP)
        assertEquals("writing", writeDeep.primary())
        assertTrue(writeDeep.deepSearch)
        assertTrue(CapabilityCombo.needsEvidence(writeDeep, "writing"))
        assertEquals(listOf("글쓰기", "심층리서치"), writeDeep.activeLabels())

        // 코딩 + 깊게 생각하기 + 검색 → 주 능력 코딩, 보조 지침에 깊게 생각하기 + 웹 근거
        val codingCombo = CapabilityPlan(coding = true, search = Settings.SEARCH_QUICK, deepThink = true)
        assertEquals("coding", codingCombo.primary())
        assertEquals(2, codingCombo.comboCount())
        assertEquals(listOf("코딩", "검색", "깊게 생각하기"), codingCombo.activeLabels())
        val codingExtra = CapabilityCombo.extraSystem(codingCombo, "coding")
        assertTrue(codingExtra.contains(Prompt.deepThinkComboBlock()))
        assertTrue(codingExtra.contains(Prompt.webEvidenceComboBlock()))
        assertFalse(codingExtra.contains(Prompt.codingComboBlock()))
        assertTrue(CapabilityCombo.needsEvidence(codingCombo, "coding"))

        // 학습 + 글쓰기 → 주 능력 학습, 글쓰기 지침 함께 적용
        val learnWrite = CapabilityPlan(learning = true, writing = true)
        assertEquals("learning", learnWrite.primary())
        val lwExtra = CapabilityCombo.extraSystem(learnWrite, "learning")
        assertTrue(lwExtra.contains(Prompt.writingComboBlock()))
        assertFalse("주 능력 학습 지침은 중복으로 넣지 않는다", lwExtra.contains(Prompt.learningComboBlock()))
        assertFalse(CapabilityCombo.needsEvidence(learnWrite, "learning"))

        // 검색 단독 → 사전 근거 수집 없음 · 조합 아님
        val searchOnly = CapabilityPlan(search = Settings.SEARCH_DEEP)
        assertEquals("search", searchOnly.primary())
        assertFalse(searchOnly.isCombo)
        assertFalse(CapabilityCombo.needsEvidence(searchOnly, "search"))
        // 깊게 생각하기 단독
        assertEquals("deep", CapabilityPlan(deepThink = true).primary())
        // 아무것도 없음
        val none = CapabilityPlan()
        assertEquals("general", none.primary())
        assertFalse(none.isCombo)
        assertEquals(emptyList<String>(), none.activeLabels())
        assertTrue(CapabilityCombo.extraSystem(none, "general").isEmpty())

        // 프롬프트 블록 존재
        assertTrue(Prompt.learningComboBlock().contains("Guided Learning"))
        assertTrue(Prompt.writingComboBlock().contains("{boxstart"))
        assertTrue(Prompt.codingComboBlock().contains("QA"))
        assertTrue(Prompt.deepThinkComboBlock().contains("반례"))
        assertTrue(Prompt.webEvidenceComboBlock().contains("출처 번호"))
    }

    @Test fun agentEngineAppliesCombinedCapabilities() {
        val e = engineSrc()
        // 능력 계획 · 조합 지침 · 사전 웹 근거 수집
        assertTrue(e.contains("data class CapabilityPlan("))
        assertTrue(e.contains("object CapabilityCombo {"))
        assertTrue(e.contains("fun extraSystem(plan: CapabilityPlan, primary: String): String"))
        assertTrue(e.contains("fun needsEvidence(plan: CapabilityPlan, primary: String): Boolean"))
        assertTrue(e.contains("private data class WebBrief("))
        assertTrue(e.contains("private suspend fun gatherWebBrief(goal: String, deep: Boolean): WebBrief"))
        assertTrue(e.contains("val plan = CapabilityPlan.from(app.settings)"))

        // 학습: 검색이 함께면 먼저 근거 수집 → 조합 지침 + 근거를 프롬프트에, 출처를 답변 카드로
        val learning = e.substring(e.indexOf("private suspend fun runLearning("), e.indexOf("private suspend fun runWriting("))
        assertTrue(learning.contains("CapabilityCombo.needsEvidence(plan, \"learning\")"))
        assertTrue(learning.contains("gatherWebBrief(goal, plan.deepSearch)"))
        assertTrue(learning.contains("CapabilityCombo.extraSystem(plan, \"learning\")"))
        assertTrue(learning.contains("append(comboExtra)"))
        assertTrue(learning.contains("brief.userBlock()"))
        assertTrue(learning.contains("sources = if (status == \"done\") briefSources else emptyList()"))

        // 글쓰기: 검색이 함께면 근거 → 장문 글쓰기 + 다른 능력 지침
        val writing = e.substring(e.indexOf("private suspend fun runWriting("), e.indexOf("private fun cameraFrameInstruction"))
        assertTrue(writing.contains("CapabilityCombo.needsEvidence(plan, \"writing\")"))
        assertTrue(writing.contains("CapabilityCombo.extraSystem(plan, \"writing\")"))
        assertTrue(writing.contains("Prompt.writingUser(aiGoal(goal), conversationContext) + brief.userBlock()"))
        assertTrue(writing.contains("append(comboExtra)"))
        assertTrue(writing.contains("sources = if (status == \"done\") briefSources else emptyList()"))

        // 검색: 검색 뒤 학습·글쓰기·코딩·깊게 생각하기 지침을 함께 적용
        val web = e.substring(e.indexOf("private suspend fun runWebAnswer("), e.indexOf("private suspend fun runCoding("))
        assertTrue(web.contains("CapabilityCombo.extraSystem(plan, \"search\")"))
        assertTrue(web.contains("baseSys + comboExtra"))

        // 코딩: 검색 근거를 먼저 모아 시스템 프롬프트에 첨부 + 깊게 생각하기·학습·글쓰기 지침 함께
        val coding = e.substring(e.indexOf("private suspend fun runCoding("), e.indexOf("fun rememberArtifact("))
        assertTrue(coding.contains("CapabilityPlan.from(app.settings)"))
        assertTrue(coding.contains("CapabilityCombo.needsEvidence(capPlan, \"coding\")"))
        assertTrue(coding.contains("CapabilityCombo.extraSystem(capPlan, \"coding\") + brief.userBlock()"))
        assertTrue(coding.contains("Prompt.codingPlanSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock()"))
        assertTrue(coding.contains("Prompt.codingCodeSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock()"))

        // 라우팅: 코딩이 글쓰기·검색보다 먼저(조합 시) · 기존 검증 문구도 유지
        val start = e.substring(e.indexOf("private fun start(goal: String"), e.indexOf("// ─────────── 순수 대화 경로"))
        assertTrue(start.contains("val codingRequested = attachments.isEmpty() && !scheduleIntent && !openOrBg"))
        assertTrue(start.contains("val writingIntent = attachments.isEmpty() && !scheduleIntent && app.settings.writingMode && !codingRequested && !openOrBg"))
        assertTrue(start.contains("val deepIntent = attachments.isEmpty() && !scheduleIntent && !writingIntent && !explicitSearch && !codingRequested"))
        assertTrue(start.indexOf("val coding = codingRequested") < start.indexOf("if (writingIntent) {"))
        assertTrue("주 능력 우선순위: learning → coding → writing → search → deep",
            start.contains("codingPre -> ChatSession.MODE_CODING") && start.contains("writingPre -> ChatSession.MODE_WRITING"))
    }

    // ─────────── 4. UI 클릭 반응성 · 렉 최소화 ───────────

    @Test fun bouncyClickAndThemeRenderAreLightweight() {
        val t = themeSrc()
        // clickable 이 scale 바깥(먼저)에 와야 누를 때 축소된 영역 때문에 탭이 취소되지 않는다
        val bc = t.substring(t.indexOf("fun Modifier.bouncyClick("), t.indexOf("fun CircleButton("))
        assertTrue(bc.contains("clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)"))
        assertTrue(bc.contains(".scale(s)"))
        assertTrue(bc.indexOf(".clickable(") < bc.indexOf(".scale(s)"))
        assertFalse("pointerInput/detectTapGestures 를 쓰지 않는다", bc.contains("pointerInput") || bc.contains("detectTapGestures"))
        assertTrue(bc.contains("Spring.StiffnessHigh"))
        // 작은 원형 버튼 터치 영역 확대
        assertTrue(t.contains(".minimumInteractiveComponentSize()"))
        // NexusTheme: 팔레트는 blend 가 바뀔 때만 계산하고 SideEffect 로 반영 · ColorScheme 은 remember
        assertTrue(t.contains("val palette = remember(blend) {"))
        assertTrue(t.contains("SideEffect { NexusColors.applyPalette(palette) }"))
        assertTrue(t.contains("val scheme = remember(palette) { nexusScheme(palette) }"))
        assertTrue(t.contains("private fun nexusScheme(p: NexusPalette): ColorScheme"))
        // glow Paint 캐시 (매 프레임 Paint/BlurMaskFilter 생성 제거)
        assertTrue(t.contains("glowPaintCache"))
        assertTrue(t.contains("cachedGlowPaint("))

        // HomeScreen: 말풍선마다 animateContentSize 를 걸지 않는다 (타자·스크롤 프레임 보호)
        val h = homeSrc()
        val nexusBranch = h.substring(h.indexOf("Role.NEXUS -> {"))
        assertFalse(nexusBranch.substring(0, 600).contains("animateContentSize(NexusMotion.springBouncy())"))
        // 무거운 라우팅 후보 계산은 IO 로 빼고, 새 계산이 끝날 때까지 이전 값을 유지해 깜빡임을 막는다
        assertTrue(h.contains("var usableCount by remember { mutableStateOf<Int?>(null) }"))
        assertTrue(h.contains("LaunchedEffect(settingsVer, keysVer) {"))
        assertTrue(h.contains("withContext(Dispatchers.IO) { runCatching { app.router.candidates().size }"))
        assertTrue(h.contains("var chain by remember { mutableStateOf<List<com.nexus.agent.ai.ChainItem>>(emptyList()) }"))
        // 활성 칩 닫기 버튼 터치 영역 28dp
        assertTrue(h.contains("Modifier.size(28.dp).clip(CircleShape).bouncyClick { onRemove() }"))

        // 모델 화면: 파일 스캔을 IO 로 · 설치 여부는 이름 집합으로
        val models = src("src/main/java/com/nexus/agent/ui/ModelsScreen.kt")
        assertTrue(models.contains("var installed by remember { mutableStateOf<List<File>>(emptyList()) }"))
        assertTrue(models.contains("LaunchedEffect(modelVer, ver) {"))
        assertTrue(models.contains("withContext(Dispatchers.IO) { runCatching { app.localModels.installedFiles() }"))
        assertTrue(models.contains("val installedNames = remember(installed) { installed.map { it.name }.toSet() }"))

        // 설정 허브: 엔진 요약 계산도 IO 로 (이전 요약 유지)
        val hub = src("src/main/java/com/nexus/agent/ui/SettingsHub.kt")
        assertTrue(hub.contains("var engine by remember { mutableStateOf(\"\") }"))
        assertTrue(hub.contains("LaunchedEffect(ver, keyVer, routingMode, singleKey) {"))
        assertTrue(hub.contains("withContext(Dispatchers.IO)"))
    }

    // ─────────── 5. 펼침/접힘 화살표 방향 (접힘 ▼ / 펼침 ▲) ───────────

    @Test
    fun expandArrowsPointDownWhenCollapsedAndUpWhenExpanded() {
        val h = homeSrc()
        val rh = src("src/main/java/com/nexus/agent/ui/RichBlocks.kt")
        val models = src("src/main/java/com/nexus/agent/ui/ModelsScreen.kt")
        // 사고과정/진행 카드: 접힘 = ↓(0f) · 펼침 = ↑(180f)
        assertTrue(h.contains("GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 15.dp, modifier = Modifier.rotate(if (expanded) 180f else 0f))"))
        // 참여 AI 분석 · 출처 카드
        assertTrue(h.contains("GlyphIcon(Glyph.DOWN, NexusColors.Faint, size = 12.dp, modifier = Modifier.rotate(if (open) 180f else 0f))"))
        // 문서 박스: 접힘 = ▼(DOWN) · 펼침 = CHEVRON -90°(▲)
        assertTrue(rh.contains("GlyphIcon(if (expanded) Glyph.CHEVRON else Glyph.DOWN, NexusColors.Mist, size = 12.dp, modifier = Modifier.rotate(if (expanded) -90f else 0f))"))
        // spoiler: 접힘 = ▼(0f) · 펼침 = ▲(180f) — 예전엔 펼침에 +90°(아래)로 거꾸로였다
        val spoiler = rh.substring(rh.indexOf("private fun SpoilerView("), rh.indexOf("// ── {widget:"))
        assertTrue(spoiler.contains("animateFloatAsState(if (open) 180f else 0f"))
        assertTrue(spoiler.contains("GlyphIcon(Glyph.DOWN, NexusColors.Mist, size = 13.dp, modifier = Modifier.rotate(rot))"))
        assertFalse(spoiler.contains("if (open) 90f else 0f"))
        // 무료 AI 한도 요약 카드: 접힘 = ▼ · 펼침 = ▲
        assertTrue(models.contains("GlyphIcon(Glyph.DOWN, NexusColors.Accent, size = 16.dp, modifier = Modifier.rotate(if (showInfo) 180f else 0f))"))
    }

    // ─────────── 5-b. 대화·학습 타임아웃 확대 (응답 늦음 타임아웃 수리) ───────────

    @Test fun chatAndLearningTimeoutsAreGenerous() {
        val e = engineSrc()
        val chat = e.substring(e.indexOf("private suspend fun runChat("), e.indexOf("private suspend fun runImageChat("))
        // 온라인 3분 · 오프라인/로컬 6분, 모델 시도당 60초 / 300초
        assertTrue(chat.contains("withTimeout(if (offline) 360_000L else 180_000L)"))
        assertTrue(chat.contains("attemptTimeoutMs = if (offline) 300_000L else 60_000L"))
        assertFalse(chat.contains("withTimeout(if (offline) 300_000L else 60_000L)"))
        assertFalse(chat.contains("attemptTimeoutMs = if (offline) 240_000L else 30_000L"))

        val learning = e.substring(e.indexOf("private suspend fun runLearning("), e.indexOf("private suspend fun runWriting("))
        assertTrue(learning.contains("val localOnly = runCatching { app.router.isOffline() }.getOrDefault(false)"))
        assertTrue(learning.contains("withTimeout(if (localOnly) 360_000L else 180_000L)"))
        assertTrue(learning.contains("attemptTimeoutMs = if (localOnly) 300_000L else 60_000L"))
        assertFalse(learning.contains("withTimeout(90_000L)"))
    }

    // ─────────── 6. 버전 42 ───────────

    @Test fun versionBumpedTo142() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 42 이상이어야 한다 (실제 $code)", code >= 42)
        assertTrue(props.contains("versionName=1.0.$code"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.42"))
        assertTrue(readme.contains("Supertonic-3"))
        assertTrue(readme.contains("능력 중복"))
        assertTrue(readme.contains("bouncyClick") || readme.contains("클릭"))
    }
}
