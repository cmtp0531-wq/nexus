package com.nexus.agent.face

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * 1.0.63 — 내 얼굴 프로필 저장소 (온디바이스 전용).
 *  - `filesDir/face_profile.json` 에 숫자 특징 벡터만 저장한다. 얼굴 사진·카메라 영상 원본은 저장하지 않는다.
 *  - 외부 서버로 보내는 코드가 없다.
 */
class FaceProfileStore(context: Context) {
    private val ctx: Context = context.applicationContext
    private val file: File get() = File(ctx.filesDir, "face_profile.json")

    private val _profile = MutableStateFlow<FaceProfile?>(null)
    val profile: StateFlow<FaceProfile?> = _profile

    private val _lastError = MutableStateFlow("")
    val lastError: StateFlow<String> = _lastError

    /** 1.0.65 — 얼굴인식 프로필이 등록·삭제될 때 계정 동기화(FirebaseSync)에 알린다 */
    var onChange: (() -> Unit)? = null
    private var suppressOnChange = false

    init {
        _profile.value = load()
    }

    /**
     * 1.0.69 — 잠금에 쓸 수 있는 유효한 프로필인지: MobileFaceNet 임베딩(192차원)을 가진 샘플이 하나 이상 있어야 한다.
     * 1.0.63~1.0.68 에서 등록한 임베딩 없는 구버전 프로필은 false → 잠그지 않고 재등록을 안내한다(잠금 먹통 방지).
     */
    fun hasProfile(): Boolean = FaceProfileCalc.hasValidEmbeddingProfile(_profile.value)

    /** 1.0.69 — 임베딩 유무와 관계없이 저장된 얼굴 프로필이 있는지 (화면 표시 · 재등록 안내용) */
    fun hasAnyProfile(): Boolean = _profile.value?.samples?.isNotEmpty() == true

    /** 1.0.69 — 구버전 프로필이 남아 있어 재등록이 필요한지 */
    fun needsReenroll(): Boolean = FaceLockPolicy.needsReenroll(hasAnyProfile(), hasProfile())

    fun sampleCount(): Int = _profile.value?.samples?.size ?: 0

    fun load(): FaceProfile? = runCatching {
        if (file.exists()) FaceProfile.fromJson(JSONObject(file.readText())) else null
    }.getOrNull()

    fun save(p: FaceProfile) {
        runCatching { file.writeText(p.toJson().toString()) }
        _profile.value = p
        if (!suppressOnChange) onChange?.invoke()
    }

    /**
     * 5컷 등 여러 샘플을 한 번에 학습·저장한다 (최대 MAX_SAMPLES 컷)
     * 1.0.69 — 눈을 뜬(주시 확인) 컷 + MobileFaceNet 임베딩이 있는 컷만 유효한 샘플로 인정한다.
     */
    fun enroll(samples: List<FaceSample>, now: Long = System.currentTimeMillis()): Boolean {
        val valid = samples.filter {
            it.patch.size == FaceProfileCalc.PATCH_SIZE && it.eyesOpen && FaceProfileCalc.isValidEmbedding(it.embedding)
        }
        if (valid.isEmpty()) {
            _lastError.value = "학습할 얼굴 샘플이 없어요. 눈을 뜨고 얼굴이 잘 보이게 다시 촬영해 주세요."
            return false
        }
        save(FaceProfile(samples = valid.take(FaceProfileCalc.MAX_SAMPLES), enrolledAt = now))
        _lastError.value = ""
        return true
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
        _profile.value = null
        _lastError.value = ""
        if (!suppressOnChange) onChange?.invoke()
    }

    /** 1.0.65 — 계정 동기화용 얼굴인식 프로필 JSON (미등록이면 빈 문자열) */
    fun exportJson(): String = (_profile.value ?: load())?.toJson()?.toString().orEmpty()

    /** 1.0.65 — 클라우드에서 내려온 얼굴인식 프로필 JSON 을 적용한다 (업로드 역호출 없음) */
    fun applyJson(json: String?) {
        val t = json?.trim().orEmpty()
        suppressOnChange = true
        try {
            if (t.isEmpty() || t == "null") {
                runCatching { if (file.exists()) file.delete() }
                _profile.value = null
                return
            }
            val p = runCatching { FaceProfile.fromJson(JSONObject(t)) }.getOrNull() ?: return
            if (p.samples.isEmpty()) {
                runCatching { if (file.exists()) file.delete() }
                _profile.value = null
                return
            }
            runCatching { file.writeText(p.toJson().toString()) }
            _profile.value = p
        } finally {
            suppressOnChange = false
        }
    }

    fun match(sample: FaceSample?, sensitivity: FaceSensitivity): FaceMatch =
        FaceProfileCalc.match(_profile.value, sample, sensitivity)
}
