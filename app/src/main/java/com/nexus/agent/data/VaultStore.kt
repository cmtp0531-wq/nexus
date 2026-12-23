package com.nexus.agent.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.37 — 피클식 암호화 로그인 금고(Vault)의 항목 하나.
 *  - [site] 서비스/사이트 이름 (예: naver, github, google)
 *  - [username] 아이디·이메일, [password] 비밀번호, [note] 메모
 */
data class VaultEntry(
    val site: String,
    val username: String,
    val password: String,
    val note: String = "",
)

/**
 * 1.0.37 — 암호화 로그인 금고.
 *
 *  - 모든 항목(사이트·아이디·비밀번호·메모)은 [SecureStore] (Android Keystore AES-256-GCM)로
 *    암호화된 하나의 JSON 덩어리로만 기기에 저장된다. APK·평문 파일에는 아무 값도 남지 않는다.
 *  - **AI 평문 차단 원칙**: AI 프롬프트·대화 기록·도구 로그에서는 실제 비밀번호를 절대 쓰지 않는다.
 *    대신 `{{VAULT:사이트:PASSWORD}}` 자리표시자만 전달하고, 실제 입력이 필요할 때만
 *    AgentEngine 이 앱 내부에서 [resolveText] 로 복호화해 입력란에 넣는다. 로그에는 [MASK] (`••••`)만 남긴다.
 */
class VaultStore(private val secure: SecureStore) {

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val storeKey = "vault_entries_v1"

    /** 1.0.56 — 금고 저장·삭제 시 같은 계정 동기화에 알린다 */
    var onChange: (() -> Unit)? = null

    fun entries(): List<VaultEntry> = parseEntries(secure.get(storeKey))

    fun find(site: String): VaultEntry? {
        val k = cleanSite(site)
        if (k.isEmpty()) return null
        return entries().firstOrNull { cleanSite(it.site).equals(k, ignoreCase = true) }
    }

    fun has(site: String): Boolean = find(site) != null

    /** 항목 저장(같은 사이트는 덮어쓰기). [site] 가 비면 아무것도 하지 않는다. */
    fun save(site: String, username: String, password: String, note: String = ""): Boolean {
        val s = cleanSite(site)
        if (s.isEmpty()) return false
        val list = entries().filterNot { cleanSite(it.site).equals(s, ignoreCase = true) }.toMutableList()
        list += VaultEntry(
            site = s,
            username = username.trim().take(120),
            password = password.trim().take(200),
            note = note.trim().take(200),
        )
        secure.put(storeKey, toJson(list))
        _version.value = _version.value + 1
        onChange?.invoke()
        return true
    }

    fun delete(site: String) {
        val k = cleanSite(site)
        val before = entries()
        val after = before.filterNot { cleanSite(it.site).equals(k, ignoreCase = true) }
        if (after.size != before.size) {
            secure.put(storeKey, toJson(after))
            _version.value = _version.value + 1
            onChange?.invoke()
        }
    }

    fun clear() {
        if (entries().isNotEmpty()) {
            secure.put(storeKey, null)
            _version.value = _version.value + 1
            onChange?.invoke()
        }
    }

    /** 1.0.56 — 클라우드에서 복호화해 내려온 금고 JSON 을 적용한다 (업로드 역호출 없음) */
    fun applyJson(json: String?) {
        val cleaned = toJson(parseEntries(json))
        secure.put(storeKey, cleaned)
        _version.value = _version.value + 1
    }

    fun exportJson(): String = toJson(entries())

    /** [text] 안의 `{{VAULT:사이트:PASSWORD}}` 자리표시자를 실제 값으로 바꾼다. 앱 내부(입력 직전)에서만 쓴다. */
    fun resolve(text: String): String = resolveText(text, entries())

    /** [text] 안에 실제 금고 비밀번호가 평문으로 들어 있으면 `••••` 로 지운다. (로그·답변·기록용) */
    fun scrub(text: String): String = scrubText(text, entries())

    /** 자리표시자는 남기고 값만 `••••` 로 바꾼다. (도구 실행 결과 표시용) */
    fun mask(text: String): String = maskText(text)

    /** AI 프롬프트에 넣는 금고 안내. 실제 아이디·비밀번호 값은 절대 넣지 않고 자리표시자만 알려 준다. */
    fun promptSection(): String {
        val list = entries()
        if (list.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("# 암호화 금고 (로그인 정보)\n")
        sb.append("- 비밀번호·아이디는 절대 직접 적지 말고, type 의 text 에 아래 자리표시자(`{{VAULT:사이트:PASSWORD}}`)를 그대로 넣어라. 앱이 내부에서 복호화해 입력하고 실행 로그에는 •••• 로만 남는다.\n")
        list.forEach { e ->
            sb.append("- ").append(e.site).append(": 아이디 {{VAULT:").append(e.site).append(":USERNAME}} · 비밀번호 {{VAULT:").append(e.site).append(":PASSWORD}}")
            if (e.note.isNotBlank()) sb.append(" (").append(e.note.take(60)).append(")")
            sb.append('\n')
        }
        return sb.toString().trim()
    }

    companion object {
        /** 로그·화면에 가린 비밀 값 표기 */
        const val MASK = "••••"
        const val STORE_KEY = "vault_entries_v1"

        private val PLACEHOLDER = Regex(
            """\{\{\s*VAULT\s*:\s*([^:{}]+?)\s*:\s*(PASSWORD|USERNAME|NOTE)\s*\}\}""",
            RegexOption.IGNORE_CASE,
        )

        /** 사이트 이름 정리: 앞뒤 공백·중괄호·콜론 제거, 40자 제한 */
        fun cleanSite(s: String?): String =
            s.orEmpty().trim().trim('{', '}', '[', ']').replace(":", "").trim().take(40)

        fun parseEntries(json: String?): List<VaultEntry> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val site = cleanSite(o.optString("site"))
                    if (site.isEmpty()) null else VaultEntry(
                        site = site,
                        username = o.optString("username"),
                        password = o.optString("password"),
                        note = o.optString("note"),
                    )
                }
            } catch (e: Exception) {
                emptyList()
            }
        }

        fun toJson(entries: List<VaultEntry>): String {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(
                    JSONObject()
                        .put("site", cleanSite(e.site))
                        .put("username", e.username)
                        .put("password", e.password)
                        .put("note", e.note),
                )
            }
            return arr.toString()
        }

        /** text 안의 자리표시자 목록 (사이트, 필드) */
        fun placeholdersIn(text: String): List<Pair<String, String>> =
            PLACEHOLDER.findAll(text).map { it.groupValues[1].trim() to it.groupValues[2].uppercase() }.toList()

        fun hasPlaceholder(text: String): Boolean = PLACEHOLDER.containsMatchIn(text)

        /** 금고에 있으면 실제 값으로, 없으면 원래 자리표시자를 그대로 남긴다(호출부가 [missingSites] 로 확인). */
        fun resolveText(text: String, entries: List<VaultEntry>): String {
            if (!hasPlaceholder(text)) return text
            return PLACEHOLDER.replace(text) { m ->
                val site = cleanSite(m.groupValues[1])
                val field = m.groupValues[2].uppercase()
                val e = entries.firstOrNull { cleanSite(it.site).equals(site, ignoreCase = true) }
                if (e == null) m.value
                else when (field) {
                    "USERNAME" -> e.username
                    "NOTE" -> e.note
                    else -> e.password
                }
            }
        }

        /** text 안의 자리표시자 중 금고에 없는 (사이트, 필드) 목록 */
        fun missingSites(text: String, entries: List<VaultEntry>): List<String> {
            if (!hasPlaceholder(text)) return emptyList()
            return placeholdersIn(text)
                .map { it.first }
                .filter { s -> entries.none { cleanSite(it.site).equals(s, ignoreCase = true) } }
                .distinct()
        }

        /** 자리표시자를 값 대신 `••••` 로 바꾼 표시용 문자열 */
        fun maskText(text: String): String =
            if (!hasPlaceholder(text)) text else PLACEHOLDER.replace(text, MASK)

        /**
         * 로그·답변·기록용 정화:
         *  - 자리표시자는 `••••` 로,
         *  - 금고에 저장된 실제 비밀번호가 평문으로 섞여 있으면 `••••` 로 바꾼다.
         */
        fun scrubText(text: String, entries: List<VaultEntry>): String {
            var out = maskText(text)
            entries.forEach { e ->
                val p = e.password.trim()
                if (p.length >= 2 && out.contains(p)) out = out.replace(p, MASK)
            }
            return out
        }

        /** text 안에 금고 비밀번호가 평문으로 들어 있는지 (AI가 비밀번호를 직접 쓰려는 경우 차단용) */
        fun containsPlainSecret(text: String, entries: List<VaultEntry>): Boolean {
            if (hasPlaceholder(text)) return false
            return entries.any { e ->
                val p = e.password.trim()
                p.length >= 2 && text.contains(p)
            }
        }
    }
}
