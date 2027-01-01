package com.yellowdking.runnote.core.lock

import com.yellowdking.runnote.data.NoteLockInfo
import com.yellowdking.runnote.data.utcNowIso
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object NotePrivacyLockEngine {
    const val DEFAULT_ITERATIONS: Int = 120_000
    const val SALT_BYTES_LEN: Int = 16
    const val DK_BYTES_LEN: Int = 32
    const val DOMAIN_PREFIX: String = "runnote:note-lock:v1:"

    private val rng = SecureRandom()

    /**
     * Pure RFC 2898 PBKDF2-HMAC-SHA256 operating directly on UTF-8 password bytes
     * so ASCII, CJK, and emoji passcodes match Desktop Python and iOS CryptoKit/CommonCrypto bit-for-bit.
     */
    fun pbkdf2HmacSha256(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int = DK_BYTES_LEN,
    ): ByteArray {
        require(iterations >= 1) { "无效的迭代参数" }
        require(dkLen >= 1) { "无效的密钥长度" }
        val mac = Mac.getInstance("HmacSHA256")
        val keyBytes = if (passwordUtf8.isEmpty()) byteArrayOf(0) else passwordUtf8
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))

        val hLen = 32
        val blockCount = (dkLen + hLen - 1) / hLen
        val out = ByteArray(dkLen)
        val saltBlock = ByteArray(salt.size + 4)
        if (salt.isNotEmpty()) {
            salt.copyInto(saltBlock, 0)
        }

        var outOffset = 0
        for (blockIdx in 1..blockCount) {
            saltBlock[salt.size] = ((blockIdx ushr 24) and 0xFF).toByte()
            saltBlock[salt.size + 1] = ((blockIdx ushr 16) and 0xFF).toByte()
            saltBlock[salt.size + 2] = ((blockIdx ushr 8) and 0xFF).toByte()
            saltBlock[salt.size + 3] = (blockIdx and 0xFF).toByte()

            var u = mac.doFinal(saltBlock)
            val t = u.copyOf()
            for (iter in 2..iterations) {
                val nextU = mac.doFinal(u)
                u.fill(0)
                u = nextU
                for (j in 0 until hLen) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            val copyLen = minOf(hLen, dkLen - outOffset)
            t.copyInto(out, destinationOffset = outOffset, startIndex = 0, endIndex = copyLen)
            u.fill(0)
            t.fill(0)
            outOffset += copyLen
        }
        saltBlock.fill(0)
        return out
    }

    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val keyBytes = if (key.isEmpty()) byteArrayOf(0) else key
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        return mac.doFinal(message)
    }

    fun deriveVerifierBytes(
        noteId: String,
        passcode: String,
        saltBytes: ByteArray,
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray {
        val cleanId = noteId.trim()
        require(cleanId.isNotEmpty()) { "无效的笔记 ID" }
        val pwdBytes = passcode.toByteArray(Charsets.UTF_8)
        val dk = try {
            pbkdf2HmacSha256(
                passwordUtf8 = pwdBytes,
                salt = saltBytes,
                iterations = iterations.coerceAtLeast(1),
                dkLen = DK_BYTES_LEN,
            )
        } finally {
            pwdBytes.fill(0)
        }
        return try {
            val msg = "$DOMAIN_PREFIX$cleanId".toByteArray(Charsets.UTF_8)
            hmacSha256(dk, msg)
        } finally {
            dk.fill(0)
        }
    }

    fun normalizeNoteLock(raw: NoteLockInfo?): NoteLockInfo? {
        if (raw == null || !raw.enabled) return null
        val saltTrimmed = raw.salt.trim()
        val verifierTrimmed = raw.verifier.trim()
        if (saltTrimmed.isEmpty() || verifierTrimmed.isEmpty() || raw.iterations < 1) return null
        val saltBytes = try {
            Base64.getDecoder().decode(saltTrimmed)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val verifierBytes = try {
            Base64.getDecoder().decode(verifierTrimmed)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (saltBytes.size != SALT_BYTES_LEN || verifierBytes.size != DK_BYTES_LEN) {
            return null
        }
        val encoder = Base64.getEncoder()
        return NoteLockInfo(
            enabled = true,
            salt = encoder.encodeToString(saltBytes),
            iterations = raw.iterations,
            verifier = encoder.encodeToString(verifierBytes),
            updatedAt = raw.updatedAt.trim(),
        )
    }

    @JvmOverloads
    fun createNoteLockInfo(
        noteId: String,
        passcode: String,
        nowIso: String = utcNowIso(),
        saltBytes: ByteArray? = null,
        iterations: Int = DEFAULT_ITERATIONS,
    ): NoteLockInfo {
        val cleanId = noteId.trim()
        require(cleanId.isNotEmpty()) { "无效的笔记 ID" }
        if (passcode.length < 4 || passcode.trim().length < 4) {
            throw IllegalArgumentException("口令至少需要 4 位字符")
        }
        val rawSalt = saltBytes?.copyOf() ?: ByteArray(SALT_BYTES_LEN).also(rng::nextBytes)
        require(rawSalt.size == SALT_BYTES_LEN) { "盐值长度无效" }
        val effIterations = iterations.coerceAtLeast(1)
        val verifierBytes = deriveVerifierBytes(
            noteId = cleanId,
            passcode = passcode,
            saltBytes = rawSalt,
            iterations = effIterations,
        )
        val encoder = Base64.getEncoder()
        val info = NoteLockInfo(
            enabled = true,
            salt = encoder.encodeToString(rawSalt),
            iterations = effIterations,
            verifier = encoder.encodeToString(verifierBytes),
            updatedAt = nowIso.trim().ifEmpty { utcNowIso() },
        )
        verifierBytes.fill(0)
        return info
    }

    fun verifyNotePasscode(
        noteId: String,
        passcode: String,
        lockInfo: NoteLockInfo?,
    ): Boolean {
        val norm = normalizeNoteLock(lockInfo) ?: return false
        if (passcode.isEmpty()) return false
        val cleanId = noteId.trim()
        if (cleanId.isEmpty()) return false
        val saltBytes = try {
            Base64.getDecoder().decode(norm.salt)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val expectedVerifier = try {
            Base64.getDecoder().decode(norm.verifier)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val actualVerifier = try {
            deriveVerifierBytes(
                noteId = cleanId,
                passcode = passcode,
                saltBytes = saltBytes,
                iterations = norm.iterations,
            )
        } catch (_: Exception) {
            return false
        }
        return try {
            MessageDigest.isEqual(actualVerifier, expectedVerifier)
        } finally {
            actualVerifier.fill(0)
            expectedVerifier.fill(0)
        }
    }
}
