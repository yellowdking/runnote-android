package com.yellowdking.runnote.core.lock

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import com.yellowdking.runnote.data.NoteLockInfo
import com.yellowdking.runnote.data.utcNowIso
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object NotePrivacyLockEngine {
    const val DEFAULT_ITERATIONS: Int = 120_000
    const val SALT_BYTES_LEN: Int = 16
    const val DK_BYTES_LEN: Int = 32
    const val DOMAIN_PREFIX: String = "runnote:note-lock:v1:"

    private const val FEATURE_FACE_STR = "android.hardware.biometrics.face"
    private const val FEATURE_IRIS_STR = "android.hardware.biometrics.iris"

    private val rng = SecureRandom()

    @Volatile
    internal var biometricAvailableOverride: (() -> Boolean)? = null

    @Volatile
    internal var biometricAuthOverride: ((String) -> Boolean)? = null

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
            biometricAllowed = raw.biometricAllowed,
            updatedAt = raw.updatedAt.trim(),
        )
    }

    @JvmOverloads
    fun createNoteLockInfo(
        noteId: String,
        passcode: String,
        biometricAllowed: Boolean = true,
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
            biometricAllowed = biometricAllowed,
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

    fun isBiometricAvailable(context: Context): Boolean {
        biometricAvailableOverride?.let { hook ->
            return runCatching { hook() }.getOrDefault(false)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return false
        }
        return runCatching {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            if (keyguard == null || !keyguard.isDeviceSecure) {
                return@runCatching false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bm = context.getSystemService(BiometricManager::class.java) ?: return@runCatching false
                val strong = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                if (strong == BiometricManager.BIOMETRIC_SUCCESS) return@runCatching true
                val weak = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                return@runCatching weak == BiometricManager.BIOMETRIC_SUCCESS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val bm = context.getSystemService(BiometricManager::class.java) ?: return@runCatching false
                @Suppress("DEPRECATION")
                return@runCatching bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            }
            val pm = context.packageManager
            val hasBioFeature = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) ||
                pm.hasSystemFeature(FEATURE_FACE_STR) ||
                pm.hasSystemFeature(FEATURE_IRIS_STR)
            if (!hasBioFeature) return@runCatching false
            @Suppress("DEPRECATION")
            val fm = context.getSystemService(FingerprintManager::class.java)
            if (fm != null) {
                @Suppress("DEPRECATION")
                if (fm.isHardwareDetected && fm.hasEnrolledFingerprints()) {
                    return@runCatching true
                }
            }
            pm.hasSystemFeature(FEATURE_FACE_STR) || pm.hasSystemFeature(FEATURE_IRIS_STR)
        }.getOrDefault(false)
    }

    fun authenticateBiometric(
        context: Context,
        title: String = "解锁笔记",
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ): CancellationSignal? {
        biometricAuthOverride?.let { hook ->
            val ok = runCatching { hook(title) }.getOrDefault(false)
            if (ok) onSuccess() else onError("验证未通过")
            return null
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onError("当前系统不支持生物识别")
            return null
        }
        if (!isBiometricAvailable(context)) {
            onError("生物识别不可用")
            return null
        }
        val completed = AtomicBoolean(false)
        val signal = CancellationSignal()
        return try {
            val executor = ContextCompat.getMainExecutor(context)
            val promptTitle = title.trim().ifEmpty { "解锁笔记" }
            val prompt = BiometricPrompt.Builder(context)
                .setTitle(promptTitle)
                .setNegativeButton("取消", executor) { _, _ ->
                    if (completed.compareAndSet(false, true)) {
                        onError("")
                    }
                }
                .build()
            prompt.authenticate(
                signal,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        if (completed.compareAndSet(false, true)) {
                            onSuccess()
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (completed.compareAndSet(false, true)) {
                            val canceled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                                errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                            if (canceled) {
                                onError("")
                            } else {
                                onError(errString?.toString()?.trim().orEmpty().ifEmpty { "验证未通过" })
                            }
                        }
                    }
                },
            )
            signal
        } catch (_: Throwable) {
            if (completed.compareAndSet(false, true)) {
                onError("验证未通过")
            }
            null
        }
    }
}
