package com.nexus.agent.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 1.0.56 — 구글 계정 동기화 종단간 암호화(E2E) 순수 유틸 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - 같은 Google 계정(uid) + 앱 고정 솔트로 PBKDF2-HMAC-SHA256 키(256비트)를 기기 안에서 파생한다.
 *  - Firestore 에 올리는 API 키·금고·대화 기록·플러그인 상태는 모두 AES-256-GCM 으로 암호화한 문자열
 *    (`v1:` + Base64(12바이트 IV ‖ 암호문 ‖ 16바이트 태그))만 저장한다.
 *  - 서버(클라우드 DB)가 통째로 털려도 uid 와 암호문만으로는 평문을 열 수 없다.
 *  - 같은 계정으로 로그인한 내 다른 기기는 같은 uid 로 같은 키를 파생해 자동으로 복호화한다.
 */
object CloudCrypto {
    const val PREFIX = "v1:"
    const val APP_SALT = "nox-e2e-cloud-v1"
    const val PBKDF2_ITERATIONS = 100_000
    const val KEY_BITS = 256
    const val GCM_TAG_BITS = 128
    const val IV_BYTES = 12
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private val random = SecureRandom()
    private val keyCache = ConcurrentHashMap<String, SecretKey>()

    /** uid + 앱 고정 솔트로 AES-256 키를 파생한다 (같은 uid 면 어느 기기에서나 같은 키) */
    fun deriveKey(uid: String, salt: String = APP_SALT): SecretKey {
        val cacheKey = "$salt|$uid"
        keyCache[cacheKey]?.let { return it }
        val spec = PBEKeySpec(uid.toCharArray(), salt.toByteArray(Charsets.UTF_8), PBKDF2_ITERATIONS, KEY_BITS)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val key = SecretKeySpec(raw, "AES")
        keyCache[cacheKey] = key
        return key
    }

    /** 평문을 AES-256-GCM 으로 암호화해 `v1:Base64(iv‖ciphertext)` 로 돌려준다 */
    fun encrypt(plaintext: String, key: SecretKey): String {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val out = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ct, 0, out, iv.size, ct.size)
        return PREFIX + Base64.getEncoder().encodeToString(out)
    }

    /** 암호문을 복호화한다. 형식이 다르거나 키가 다르거나 변조됐으면 null */
    fun decrypt(payload: String?, key: SecretKey): String? {
        if (payload == null || !payload.startsWith(PREFIX)) return null
        return runCatching {
            val all = Base64.getDecoder().decode(payload.removePrefix(PREFIX))
            if (all.size <= IV_BYTES) return null
            val iv = all.copyOfRange(0, IV_BYTES)
            val ct = all.copyOfRange(IV_BYTES, all.size)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    fun encryptForUid(plaintext: String, uid: String): String = encrypt(plaintext, deriveKey(uid))

    fun decryptForUid(payload: String?, uid: String): String? = decrypt(payload, deriveKey(uid))

    fun isEncrypted(payload: String?): Boolean = payload != null && payload.startsWith(PREFIX)

    /** 1.0.56 — 민감 문자열(키·토큰)의 SHA-256 지문 앞 8자 (디버그·검증용, 원문은 남기지 않는다) */
    fun fingerprint(text: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return d.take(4).joinToString("") { "%02x".format(it) }
    }
}
