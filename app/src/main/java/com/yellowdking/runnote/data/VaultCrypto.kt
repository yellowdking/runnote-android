package com.yellowdking.runnote.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

open class VaultCryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)
class VaultAuthException(message: String, cause: Throwable? = null) : VaultCryptoException(message, cause)
class VaultCorruptionException(message: String, cause: Throwable? = null) : VaultCryptoException(message, cause)
class VaultLockedException(message: String = "请先解锁") : Exception(message)

@Serializable
data class KdfParams(
    val algorithm: String = "pbkdf2_sha256",
    val iterations: Int = VaultCrypto.DEFAULT_PBKDF2_ITERATIONS,
    val keyLen: Int = 32,
    @SerialName("key_len") val keyLenSnake: Int? = null,
    @SerialName("memory_cost") val memoryCostSnake: Int? = null,
    val memoryCost: Int? = null,
    val lanes: Int? = null,
    val parallelism: Int? = null,
    val salt: String,
) {
    val resolvedKeyLen: Int
        get() = keyLenSnake ?: keyLen

    val resolvedMemoryCostKiB: Int
        get() = memoryCostSnake ?: memoryCost ?: VaultCrypto.DEFAULT_ARGON2_MEMORY_KIB

    val resolvedLanes: Int
        get() = lanes ?: parallelism ?: VaultCrypto.DEFAULT_ARGON2_LANES
}

@Serializable
data class WrappedDek(
    val nonce: String,
    val ciphertext: String,
)

@Serializable
data class VaultManifest(
    val formatVersion: Int = VaultCrypto.FORMAT_VERSION,
    val vaultId: String,
    val authMode: String = "password",
    val createdAt: String = "",
    val updatedAt: String? = null,
    val kdf: KdfParams? = null,
    val localKey: String? = null,
    val wrappedDek: WrappedDek,
)

object VaultCrypto {
    val MAGIC: ByteArray = "RNVT".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION: Int = 1
    const val HEADER_SIZE: Int = 19 // magic(4) + ver(1) + kind(1) + flags(1) + nonce(12)

    const val KIND_CONFIG: Int = 1
    const val KIND_INDEX: Int = 2
    const val KIND_NOTE: Int = 3
    const val KIND_ASSET: Int = 4
    const val KIND_HISTORY: Int = 5
    const val KIND_SYNC_STATE: Int = 6

    const val FLAG_COMPRESSED: Int = 0x01
    const val DEFAULT_PBKDF2_ITERATIONS: Int = 210_000
    const val DEFAULT_ARGON2_MEMORY_KIB: Int = 65_536
    const val DEFAULT_ARGON2_ITERATIONS: Int = 3
    const val DEFAULT_ARGON2_LANES: Int = 4

    private const val GCM_TAG_BITS: Int = 128
    private const val NONCE_BYTES: Int = 12
    private const val MAX_DECOMPRESSED_BYTES: Int = 64 * 1024 * 1024
    private val rng = SecureRandom()

    fun b64Encode(raw: ByteArray): String = Base64.getEncoder().encodeToString(raw)

    fun b64Decode(text: String): ByteArray = try {
        Base64.getDecoder().decode(text.trim())
    } catch (e: IllegalArgumentException) {
        throw VaultCorruptionException("密钥编码无效", e)
    }

    fun generateDek(): ByteArray = ByteArray(32).also(rng::nextBytes)

    fun generateSalt(length: Int = 16): ByteArray = ByteArray(length).also(rng::nextBytes)

    fun deriveKek(
        password: String,
        salt: ByteArray,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
        keyLen: Int = 32,
    ): ByteArray {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations.coerceAtLeast(1), keyLen * 8)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("密钥派生失败", e)
        } finally {
            chars.fill('\u0000')
            spec.clearPassword()
        }
    }

    fun deriveArgon2idKek(
        password: String,
        salt: ByteArray,
        memoryCostKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
        iterations: Int = DEFAULT_ARGON2_ITERATIONS,
        lanes: Int = DEFAULT_ARGON2_LANES,
        keyLen: Int = 32,
    ): ByteArray {
        val pwdBytes = password.toByteArray(Charsets.UTF_8)
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(iterations.coerceAtLeast(1))
            .withMemoryAsKB(memoryCostKiB.coerceAtLeast(8))
            .withParallelism(lanes.coerceAtLeast(1))
            .withSalt(salt)
            .build()
        return try {
            val gen = Argon2BytesGenerator()
            gen.init(params)
            val out = ByteArray(keyLen)
            gen.generateBytes(pwdBytes, out, 0, out.size)
            out
        } catch (e: Exception) {
            throw VaultCryptoException("密钥派生失败", e)
        } finally {
            pwdBytes.fill(0)
            params.clear()
        }
    }

    fun deriveKek(password: String, kdf: KdfParams): ByteArray {
        val salt = b64Decode(kdf.salt)
        if (salt.isEmpty()) {
            throw VaultCorruptionException("无效的密钥盐值")
        }
        val keyLen = kdf.resolvedKeyLen
        if (keyLen !in 16..64) {
            throw VaultCorruptionException("无效的派生密钥长度")
        }
        return when (val alg = kdf.algorithm.trim().lowercase()) {
            "pbkdf2_sha256", "pbkdf2-hmac-sha256", "" -> {
                if (kdf.iterations < 1) {
                    throw VaultCorruptionException("无效的密钥迭代参数")
                }
                deriveKek(password, salt, iterations = kdf.iterations, keyLen = keyLen)
            }
            "argon2id" -> {
                val memKiB = kdf.resolvedMemoryCostKiB
                val lanes = kdf.resolvedLanes
                if (kdf.iterations !in 1..64 || memKiB !in 8..1_048_576 || lanes !in 1..64) {
                    throw VaultCorruptionException("无效的密钥派生参数")
                }
                deriveArgon2idKek(
                    password = password,
                    salt = salt,
                    memoryCostKiB = memKiB,
                    iterations = kdf.iterations,
                    lanes = lanes,
                    keyLen = keyLen,
                )
            }
            else -> throw VaultCorruptionException("不支持的密钥派生算法: $alg")
        }
    }

    private fun wrapAad(vaultId: String, authMode: String, version: Int): ByteArray =
        "runnote:wrap:v$version:$vaultId:$authMode".toByteArray(Charsets.UTF_8)

    fun wrapDek(
        dek: ByteArray,
        kek: ByteArray,
        vaultId: String,
        authMode: String,
        version: Int = FORMAT_VERSION,
    ): WrappedDek {
        val nonce = ByteArray(NONCE_BYTES).also(rng::nextBytes)
        val aad = wrapAad(vaultId, authMode, version)
        val ct = aesGcmEncrypt(dek, kek, nonce, aad)
        return WrappedDek(nonce = b64Encode(nonce), ciphertext = b64Encode(ct))
    }

    fun unwrapDek(
        wrapped: WrappedDek,
        kek: ByteArray,
        vaultId: String,
        authMode: String,
        version: Int = FORMAT_VERSION,
    ): ByteArray {
        val dek = try {
            val nonce = b64Decode(wrapped.nonce)
            val ct = b64Decode(wrapped.ciphertext)
            if (nonce.size != NONCE_BYTES || ct.size < GCM_TAG_BITS / 8) {
                throw VaultCorruptionException("无效的密钥封装参数")
            }
            val aad = wrapAad(vaultId, authMode, version)
            aesGcmDecrypt(ct, kek, nonce, aad)
        } catch (e: VaultCorruptionException) {
            throw e
        } catch (e: VaultAuthException) {
            throw e
        } catch (e: Exception) {
            throw VaultAuthException("密码不正确", e)
        }
        if (dek.size != 32) {
            throw VaultCorruptionException("无效的数据密钥长度")
        }
        return dek
    }

    fun encryptEnvelope(
        data: ByteArray,
        dek: ByteArray,
        kind: Int,
        fileId: String,
        compress: Boolean = true,
    ): ByteArray {
        val flags = if (compress) FLAG_COMPRESSED else 0
        val payload = if (compress) zlibCompress(data) else data
        val nonce = ByteArray(NONCE_BYTES).also(rng::nextBytes)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            val out = ByteArray(HEADER_SIZE + cipher.getOutputSize(payload.size))
            MAGIC.copyInto(out, 0)
            out[4] = FORMAT_VERSION.toByte()
            out[5] = kind.toByte()
            out[6] = flags.toByte()
            nonce.copyInto(out, 7)
            cipher.updateAAD(out, 0, HEADER_SIZE)
            val fileIdBytes = fileId.toByteArray(Charsets.UTF_8)
            if (fileIdBytes.isNotEmpty()) {
                cipher.updateAAD(fileIdBytes)
            }
            val written = cipher.doFinal(payload, 0, payload.size, out, HEADER_SIZE)
            if (HEADER_SIZE + written == out.size) out else out.copyOf(HEADER_SIZE + written)
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("加密失败", e)
        }
    }

    fun decryptEnvelope(
        blob: ByteArray,
        dek: ByteArray,
        expectedKind: Int?,
        fileId: String,
    ): ByteArray {
        if (blob.size < HEADER_SIZE + 16) {
            throw VaultCorruptionException("加密文件已损坏或长度不足")
        }
        for (i in MAGIC.indices) {
            if (blob[i] != MAGIC[i]) {
                throw VaultCorruptionException("非润记加密文件格式")
            }
        }
        val version = blob[4].toInt() and 0xFF
        val kind = blob[5].toInt() and 0xFF
        val flags = blob[6].toInt() and 0xFF

        if (version != FORMAT_VERSION) {
            throw VaultCorruptionException("不支持的加密格式版本: $version")
        }
        if (expectedKind != null && kind != expectedKind) {
            throw VaultCorruptionException("文件类型标识不匹配")
        }

        val payload = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(dek, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, blob, 7, NONCE_BYTES),
            )
            cipher.updateAAD(blob, 0, HEADER_SIZE)
            val fileIdBytes = fileId.toByteArray(Charsets.UTF_8)
            if (fileIdBytes.isNotEmpty()) {
                cipher.updateAAD(fileIdBytes)
            }
            cipher.doFinal(blob, HEADER_SIZE, blob.size - HEADER_SIZE)
        } catch (e: Exception) {
            throw VaultCorruptionException("文件校验失败，可能已损坏", e)
        }

        return if ((flags and FLAG_COMPRESSED) != 0) {
            zlibDecompress(payload)
        } else {
            payload
        }
    }

    inline fun <reified T> encryptJson(obj: T, dek: ByteArray, kind: Int, fileId: String): ByteArray {
        val raw = RunNoteJson.encodeToString(obj).toByteArray(Charsets.UTF_8)
        return encryptEnvelope(raw, dek, kind = kind, fileId = fileId, compress = true)
    }

    inline fun <reified T> decryptJson(blob: ByteArray, dek: ByteArray, expectedKind: Int?, fileId: String): T {
        val raw = decryptEnvelope(blob, dek, expectedKind = expectedKind, fileId = fileId)
        return try {
            RunNoteJson.decodeFromString<T>(raw.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            throw VaultCorruptionException("JSON 解析失败", e)
        }
    }

    fun atomicWriteBytes(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val token = ByteArray(6).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
        val tmp = File(target.parentFile, ".${target.name}.$token.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(data)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // Best-effort sync on filesystems where fd.sync is unsupported
                }
            }
            atomicMove(tmp, target)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    internal fun atomicMove(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    fun zeroBytes(buf: ByteArray?) {
        buf?.fill(0)
    }

    private fun aesGcmEncrypt(plaintext: ByteArray, key: ByteArray, nonce: ByteArray, aad: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(plaintext)
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("加密失败", e)
        }
    }

    private fun aesGcmDecrypt(ciphertext: ByteArray, key: ByteArray, nonce: ByteArray, aad: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw VaultAuthException("认证校验失败", e)
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("解密失败", e)
        }
    }

    private fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(input.size.coerceAtLeast(64))
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun zlibDecompress(input: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream(input.size.coerceAtLeast(64))
            val buf = ByteArray(8192)
            var total = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n > 0) {
                    total += n
                    if (total > MAX_DECOMPRESSED_BYTES) {
                        throw VaultCorruptionException("解压数据超过上限")
                    }
                    out.write(buf, 0, n)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
            return out.toByteArray()
        } catch (e: VaultCorruptionException) {
            throw e
        } catch (e: Exception) {
            throw VaultCorruptionException("解压失败", e)
        } finally {
            inflater.end()
        }
    }
}
