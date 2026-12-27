package com.nexus.agent.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API 키 저장소.
 * 키 값은 Android Keystore 의 AES-256-GCM 키로 암호화해서 SharedPreferences 에 넣는다.
 * APK 안에는 어떤 키도 들어 있지 않고, 사용자가 설정 화면에서 직접 넣은 값만 기기 안에 암호화되어 남는다.
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("nexus_secure", Context.MODE_PRIVATE)
    private val alias = "nexus_api_keys_v1"

    /** 키가 바뀔 때 화면이 다시 그려지도록 버전 번호를 흘려 보낸다. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    /** 키가 바뀔 때마다 Firebase 동기화에 알린다 (클라우드에서 받아 적용하는 중에는 FirebaseSync 가 무시) */
    var onChange: (() -> Unit)? = null

    private val namesKey = "__key_names__"

    // 1.0.19 — 성능: 화면을 그릴 때마다 Android Keystore 로 AES-GCM 복호화를 반복하지 않도록
    // 복호화한 값을 메모리에 캐시한다. put/applyKeyEntries/applySnapshot 에서만 갱신한다.
    private val cacheValues = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val cacheAbsent: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    /** 한 번이라도 저장된(key_*) 이름들 — 삭제 후에도 남겨 두어 동기화에서 삭제 표시("")를 보낼 수 있게 한다
     *  1.0.78 — 기기 잠금해제 PIN(key_device_unlock_pin)은 이 기기 로컬 전용이라 동기화 목록에서 뺀다 */
    fun knownKeyNames(): Set<String> = prefs.getStringSet(namesKey, emptySet()).orEmpty()
        .filter { syncedKeyName(it) }.toSet()

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String?) {
        putInternal(name, value)
        bump()
    }

    private fun putInternal(name: String, value: String?) {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) {
            prefs.edit().remove(name).apply()
            cacheValues.remove(name)
            cacheAbsent.add(name)
        } else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val enc = cipher.doFinal(v.toByteArray(Charsets.UTF_8))
            val packed = cipher.iv + enc
            prefs.edit().putString(name, Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
            cacheValues[name] = v
            cacheAbsent.remove(name)
        }
        if (syncedKeyName(name)) {
            prefs.edit().putStringSet(namesKey, knownKeyNames() + name).apply()
        }
    }

    private fun bump() {
        _version.value = _version.value + 1
        onChange?.invoke()
    }

    /** 동기화용: 한 번이라도 쓴 key_* 이름과 값 (삭제된 키는 "") */
    fun keyEntries(): Map<String, String> =
        knownKeyNames().associateWith { get(it).orEmpty() }

    /**
     * 1.0.65 — 로그아웃 시 이 계정에 속한 모든 API 키·토큰·금고 항목을 지운다.
     * (다른 계정으로 로그인했을 때 이전 계정의 키가 절대 남지 않게 한다)
     */
    fun clearAll() {
        val e = prefs.edit()
        prefs.all.keys.forEach { k -> e.remove(k) }
        e.apply()
        cacheValues.clear()
        cacheAbsent.clear()
        bump()
    }

    /** 클라우드에서 받은 키 묶음을 적용한다 ("" 면 삭제). 여러 키를 한 번에 반영하고 버전은 한 번만 올린다. */
    fun applyKeyEntries(entries: Map<String, String>) {
        var changed = false
        entries.forEach { (name, value) ->
            // 1.0.78 — 기기 잠금해제 PIN 은 클라우드 동기화로 받지 않는다 (이 기기 로컬 전용)
            // 1.0.86 — github_token(GitHub 전권 에이전트 토큰)도 계정 동기화 대상에 포함한다
            if (syncedKeyName(name)) {
                putInternal(name, value.takeIf { it.isNotBlank() })
                changed = true
            }
        }
        if (changed) bump()
    }

    fun get(name: String): String? {
        cacheValues[name]?.let { return it }
        if (name in cacheAbsent) return null
        val raw = prefs.getString(name, null)
        if (raw == null) {
            cacheAbsent.add(name)
            return null
        }
        return try {
            val packed = Base64.decode(raw, Base64.NO_WRAP)
            val iv = packed.copyOfRange(0, 12)
            val body = packed.copyOfRange(12, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            val v = String(cipher.doFinal(body), Charsets.UTF_8)
            cacheValues[name] = v
            v
        } catch (e: Exception) {
            cacheAbsent.add(name)
            null
        }
    }

    fun has(name: String): Boolean = !get(name).isNullOrBlank()

    // ─────────── 1.0.78 — 다른 기기 원격 조작 시 잠금화면 자동 해제용 기기 PIN ───────────

    /** 1.0.78 — 기기 잠금해제 PIN/비밀번호를 암호화 저장한다 (빈 값이면 삭제 · 이 기기 로컬 전용 · 클라우드 동기화 제외) */
    fun putDeviceUnlockPin(pin: String?) {
        val v = pin?.trim().orEmpty().take(32)
        putInternal(KEY_DEVICE_UNLOCK_PIN, v.takeIf { it.isNotEmpty() })
        bump()
    }

    /** 1.0.78 — 저장된 기기 잠금해제 PIN/비밀번호 (없으면 null) */
    fun getDeviceUnlockPin(): String? = get(KEY_DEVICE_UNLOCK_PIN)?.takeIf { it.isNotBlank() }

    fun hasDeviceUnlockPin(): Boolean = has(KEY_DEVICE_UNLOCK_PIN)

    /** 1.0.78 — 저장된 기기 잠금해제 PIN/비밀번호 삭제 */
    fun clearDeviceUnlockPin() {
        putInternal(KEY_DEVICE_UNLOCK_PIN, null)
        bump()
    }

    /** 화면에 보여 줄 때 쓰는 가린 값 (앞 4자리 + 뒤 4자리). */
    fun masked(name: String): String {
        val v = get(name) ?: return ""
        if (v.length <= 10) return "•".repeat(v.length)
        return v.take(4) + "•".repeat(6) + v.takeLast(4)
    }

    companion object {
        /** 1.0.78 — 기기 잠금해제 PIN/비밀번호 저장 키 (이 기기 로컬 SecureStore 에만 암호화 저장 · Firebase 동기화와 분리) */
        const val KEY_DEVICE_UNLOCK_PIN = "key_device_unlock_pin"
        /** 1.0.86 — GitHub 전권 에이전트 토큰 키 (AES-GCM 암호화 저장 · CloudLogic 계정 동기화 포함) */
        const val KEY_GITHUB_TOKEN = "github_token"

        /** 1.0.86 — 계정 동기화(keyEntries/applyKeyEntries)에 실리는 키인지: key_* 전부 + github_token */
        fun syncedKeyName(name: String): Boolean =
            (name.startsWith("key_") && name != KEY_DEVICE_UNLOCK_PIN) || name == KEY_GITHUB_TOKEN
    }
}
