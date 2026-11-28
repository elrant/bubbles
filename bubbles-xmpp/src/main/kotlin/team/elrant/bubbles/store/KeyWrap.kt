package team.elrant.bubbles.store

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cost of the Argon2id key derivation for a passphrase. It is stored next to each wrapped key, so the defaults can
 * change without locking anyone out.
 *
 * @property memoryKib memory the derivation uses, in KiB.
 * @property iterations number of passes over that memory.
 */
data class Argon2Cost(val memoryKib: Int = DEFAULT_MEMORY_KIB, val iterations: Int = DEFAULT_ITERATIONS) {
    private companion object {
        /** 64 MiB: slow enough to hurt a guessing attack, quick enough for an unlock dialog. */
        const val DEFAULT_MEMORY_KIB = 64 * 1024
        const val DEFAULT_ITERATIONS = 3
    }
}

/**
 * Wraps the 256-bit database key so that more than one secret can open it: the keyring holds it directly, and the
 * file next to the database holds copies sealed under an Argon2id passphrase key and under a recovery key.
 *
 * A sealed copy is `MAGIC + nonce + AES-256-GCM(key)`, with the purpose ("recovery", "passphrase") as extra
 * authenticated data, so one copy can't be passed off as the other.
 */
object KeyWrap {
    /** Length of the database key, of the recovery key and of keys derived from a passphrase. */
    const val KEY_BYTES = 32

    /** Length of the random salt stored with a passphrase-wrapped key. */
    const val SALT_BYTES = 16

    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val BYTE_BITS = 8
    private const val BYTE_MASK = 0xFF
    private const val CHAR_BITS = 5
    private const val CHAR_MASK = 31
    private const val GROUP_SIZE = 4
    private const val RECOVERY_CHARS = 52
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val MAGIC = "BUBKEY1".toByteArray()
    private val RANDOM = SecureRandom()

    /** [length] bytes from the system's secure random generator. */
    fun random(length: Int = KEY_BYTES): ByteArray = ByteArray(length).also(RANDOM::nextBytes)

    /** [key] sealed under [kek] for [purpose]. */
    fun wrap(kek: ByteArray, key: ByteArray, purpose: String): ByteArray {
        val nonce = random(NONCE_BYTES)
        return try {
            MAGIC + nonce + cipher(Cipher.ENCRYPT_MODE, kek, nonce, purpose).doFinal(key)
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException("AES-GCM is unavailable: ${e.message}", e)
        }
    }

    /** The key sealed in [blob], or `null` if [kek] or [purpose] is wrong or [blob] was altered. */
    fun unwrap(kek: ByteArray, blob: ByteArray, purpose: String): ByteArray? {
        val offset = MAGIC.size + NONCE_BYTES
        if (blob.size <= offset || !blob.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
        val nonce = blob.copyOfRange(MAGIC.size, offset)
        return try {
            cipher(Cipher.DECRYPT_MODE, kek, nonce, purpose).doFinal(blob, offset, blob.size - offset)
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    /** A wrapping key from [passphrase] and [salt], through Argon2id with [cost]. */
    fun deriveKek(passphrase: CharArray, salt: ByteArray, cost: Argon2Cost): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(cost.memoryKib)
            .withIterations(cost.iterations)
            .withParallelism(1)
            .build()
        val derived = ByteArray(KEY_BYTES)
        // Bouncy Castle encodes the characters as UTF-8 unless the parameters name another converter.
        Argon2BytesGenerator().apply { init(parameters) }.generateBytes(passphrase, derived)
        return derived
    }

    /** [key] as 52 base32 letters and digits in groups of four, e.g. `ABCD-EFGH-...`, for the user to write down. */
    fun encodeRecoveryKey(key: ByteArray): String {
        require(key.size == KEY_BYTES) { "A recovery key is $KEY_BYTES bytes" }
        val text = StringBuilder()
        var buffer = 0
        var bits = 0
        for (byte in key) {
            buffer = buffer shl BYTE_BITS or (byte.toInt() and BYTE_MASK)
            bits += BYTE_BITS
            while (bits >= CHAR_BITS) {
                bits -= CHAR_BITS
                text.append(ALPHABET[buffer shr bits and CHAR_MASK])
            }
            buffer = buffer and (1 shl bits) - 1
        }
        if (bits > 0) {
            // The last letter is padded with zero bits on the right.
            val padding = CHAR_BITS - bits
            text.append(ALPHABET[buffer shl padding and CHAR_MASK])
        }
        return text.chunked(GROUP_SIZE).joinToString("-")
    }

    /** The key written as [code] by [encodeRecoveryKey]; case, dashes and spaces don't matter. `null` if malformed. */
    fun decodeRecoveryKey(code: String): ByteArray? {
        val letters = code.filterNot { it == '-' || it.isWhitespace() }.uppercase()
        val values = letters.map(ALPHABET::indexOf)
        if (values.size != RECOVERY_CHARS || values.any { it < 0 }) return null
        val key = ByteArray(KEY_BYTES)
        var buffer = 0
        var bits = 0
        var written = 0
        for (value in values) {
            buffer = buffer shl CHAR_BITS or value
            bits += CHAR_BITS
            if (bits >= BYTE_BITS) {
                bits -= BYTE_BITS
                key[written++] = (buffer shr bits).toByte()
                buffer = buffer and (1 shl bits) - 1
            }
        }
        // 52 letters hold 260 bits, 4 more than the key: those 4 are padding and must be zero.
        return key.takeIf { buffer == 0 }
    }

    private fun cipher(mode: Int, kek: ByteArray, nonce: ByteArray, purpose: String): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(kek, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(MAGIC)
            updateAAD(purpose.toByteArray())
        }
}
